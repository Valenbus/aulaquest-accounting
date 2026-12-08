package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseConfirmedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectivePurchaseRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyingCommand;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Charges every contribution of a collective goal in one transaction, all or nothing.
 *
 * <p>What this class owns: the idempotency and the reply (through {@link CommandReplyProcessor}),
 * the deterministic order in which the accounts are locked, and the all-or-nothing rule against
 * what Market listed. What it does not own: the write of a single contribution, which is
 * {@link CollectiveChargeService}, and the debit type, which belongs to the coins domain.</p>
 *
 * <p><b>Why the order matters.</b> Each contribution locks its own account, so a batch takes N
 * locks. Two batches that took them in a different order would deadlock, and the order cannot be
 * decided inside the per-hold write because it only sees one hold. The holds are therefore read
 * without a lock first, sorted by account, and only then charged.</p>
 *
 * <p>That first read is advisory: it gives a clean rejection without touching anything. The
 * authoritative check happens inside {@link CollectiveChargeService#chargeOne}, which re-reads the
 * hold with a lock. A hold that changed in between makes that call throw, the single transaction
 * rolls back and the command is answered COLLECTIVE_PURCHASE_REJECTED, so a stale read can never
 * charge wrongly.</p>
 */
// CommentSize: documents the all-or-nothing contract with Market. GodClass: one batch has to
// validate, order the locks, answer and audit in one place; the resend check of HU134 already
// lives in ChargedGoalFinder, and splitting the rest would scatter the all-or-nothing rule.
@SuppressWarnings({"PMD.CommentSize", "PMD.GodClass"})
public class CollectiveChargeProcessor {

    /** Aggregate of every coin-hold message. */
    private static final String AGGREGATE_TYPE = AggregateTopicResolver.AGGREGATE_COIN_HOLD;

    /** Separator of the composite partition key. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Audit action of a collective charge. */
    private static final String AUDIT_ACTION = "COLLECTIVE_PURCHASE_CONFIRM";

    /** Prefix of every rejection detail that names one contribution. */
    private static final String HOLD = "Hold ";

    /** Audit reason of the invariant the batch found broken, as in the single confirm. */
    private static final String BROKEN_BALANCE_INVARIANT = "TOTAL_BALANCE_BELOW_RESERVED";

    /** Reason of the audit line of a goal asked again after it was charged. */
    private static final String ALREADY_CHARGED = "ALREADY_CHARGED";

    /** Smallest batch limit that lets any batch through at all. */
    private static final int MIN_BATCH_SIZE = 1;

    /**
     * Order in which a batch locks and charges its contributions, and so the order of hold_ids in
     * its confirmation. By text, not with UUID.compareTo, which compares signed numbers: it is the
     * order of the database, so a batch cannot deadlock with another batch nor with the expiry
     * extension, which locks in query order. A resend sorts with it too.
     */
    private static final Comparator<CoinHoldEntity> CHARGE_ORDER = Comparator
            .comparing((CoinHoldEntity hold) -> hold.getAccountId().toString())
            .thenComparing(hold -> hold.getId().toString());

    /** Transactions, idempotency and saved replies. */
    private final CommandReplyProcessor commandReplies;

    /** Charges one contribution; joins this transaction. */
    private final CollectiveChargeService collectiveCharge;

    /** Read without a lock, only to validate and to order the batch. */
    private final CoinHoldRepository holdRepository;

    /** Recognizes a goal charged before, asked again with another event_id (HU134). */
    private final ChargedGoalFinder chargedGoals;

    /** Serializes the payload of the reply. */
    private final ObjectMapper mapper;

    /** Writes the audit line of the batch. */
    private final AuditLogger auditLogger;

    /** Reads the instant the expiration of each contribution is cut against. */
    private final Clock clock;

    /** Largest batch accepted, so one command cannot lock an unbounded number of accounts. */
    private final int maxBatchSize;

    /**
     * Wires the collaborators.
     * @param commandReplyProcessor transactions, idempotency and saved replies
     * @param collectiveChargeService charges one contribution inside this transaction
     * @param coinHoldRepository read without a lock to validate and order the batch
     * @param objectMapper serializes the payload of the reply
     * @param logger writes the audit line
     * @param batchClock instant the expirations are cut against
     * @param maxBatch largest batch accepted
     */
    public CollectiveChargeProcessor(CommandReplyProcessor commandReplyProcessor,
                                     CollectiveChargeService collectiveChargeService,
                                     CoinHoldRepository coinHoldRepository, ObjectMapper objectMapper,
                                     AuditLogger logger, Clock batchClock, int maxBatch) {
        this.commandReplies = Objects.requireNonNull(commandReplyProcessor, "commandReplies");
        this.collectiveCharge = Objects.requireNonNull(collectiveChargeService, "collectiveCharge");
        this.holdRepository = Objects.requireNonNull(coinHoldRepository, "holdRepository");
        this.chargedGoals = new ChargedGoalFinder(holdRepository, collectiveCharge);
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
        this.auditLogger = Objects.requireNonNull(logger, "auditLogger");
        this.clock = Objects.requireNonNull(batchClock, "clock");
        if (maxBatch < MIN_BATCH_SIZE) {
            // A zero or negative limit would answer BATCH_TOO_LARGE to every batch, which reads
            // as a contract problem with Market instead of as the misconfiguration it is.
            throw new IllegalArgumentException("app.holds.collective.max-batch-size has to be at least 1");
        }
        this.maxBatchSize = maxBatch;
    }

    /**
     * Processes one collective charge. Returns normally once the command is applied, rejected or
     * already answered: only then can the offset be acknowledged.
     * @param context envelope data of the command
     * @param command command already validated for format
     */
    public void process(CollectiveChargeContext context, CollectiveChargeCommand command) {
        auditRedelivery(context, commandReplies.process(inbound(context), new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                return attempt(context, command);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                // Two batches of one goal at once: this one read the contributions still PENDING,
                // waited for the locks and found them charged by the other. In its own transaction
                // it reads them COMMITTED, and answers the confirmation instead of the mismatch.
                HoldCommandRejectedException holdRejection = asHoldRejection(rejection);
                return Optional.of(holdRejection)
                        .filter(mismatch -> mismatch.getReason() == HoldRejectionReason.HOLD_SET_MISMATCH)
                        .flatMap(mismatch -> alreadyCharged(context, command))
                        .orElseGet(() -> rejectionOf(context, command, holdRejection));
            }
        }));
    }

    /**
     * Records a rejection in its own transaction, for a command that cannot even be read.
     * @param context envelope data of the command
     * @param orderId goal the rejection refers to, or null when the command could not be read
     * @param courseCohortId cohort of the goal, or null when it is unknown
     * @param rejection reason and detail to publish
     */
    public void reject(CollectiveChargeContext context, String orderId, String courseCohortId,
                       HoldCommandRejectedException rejection) {
        auditRedelivery(context, commandReplies.reject(inbound(context),
                () -> rejectedMessage(context, orderId, courseCohortId, rejection)));
    }

    private OutboxMessage attempt(CollectiveChargeContext context, CollectiveChargeCommand command) {
        Optional<OutboxMessage> resent = alreadyCharged(context, command);
        if (resent.isPresent()) {
            return resent.get();
        }
        List<CoinHoldEntity> ordered = orderedBatch(command);
        BigDecimal charged = BigDecimal.ZERO;
        List<UUID> chargedIds = new ArrayList<>(ordered.size());
        for (CoinHoldEntity hold : ordered) {
            charged = charged.add(chargeOne(context, hold, command));
            chargedIds.add(hold.getId());
        }
        // Defensive: the per-hold write locks and re-reads, so a drift here means the amounts
        // moved under us. Rejecting rolls the whole batch back; nobody is left half charged.
        if (charged.compareTo(command.expectedTotalAmount()) != 0) {
            throw mismatch("Charged " + charged + " but Market expected " + command.expectedTotalAmount());
        }
        OutboxMessage message = confirmedMessage(context, command, chargedIds, charged);
        // Inside the batch transaction: written only if the reply commits too.
        auditLogger.record(audit(context, AuditResult.SUCCESS)
                .reference(command.orderId())
                .detail("settlement", command.settlement())
                .detail("holds", chargedIds.size())
                .detail("amount", charged)
                .build());
        return message;
    }

    /**
     * A goal charged before, asked again with another event_id (Market's option B, issue 311):
     * the batch lists exactly the COMMITTED contributions of the goal, for the same total and the
     * same settlement as the first charge. The answer is the confirmation of that first charge,
     * with a new event_id and this command's correlation_id, and nothing is debited again. A
     * redelivery with the same event_id never gets here: CommandReplyProcessor resends the saved
     * reply. Anything that differs from the first charge is not a resend and goes on as before.
     *
     * <p>Read without locks: COMMITTED is terminal and a debit entry never changes.</p>
     * @param context envelope data, for the reply and the audit line
     * @param command command being answered
     * @return the confirmation of the first charge, or empty when the goal was not charged this way
     */
    private Optional<OutboxMessage> alreadyCharged(CollectiveChargeContext context, CollectiveChargeCommand command) {
        return chargedGoals.find(command, CHARGE_ORDER).map(goal -> {
            OutboxMessage message = confirmedMessage(context, command, goal.holdIds(), goal.total());
            auditLogger.record(audit(context, AuditResult.DUPLICATE)
                    .reference(command.orderId())
                    .reason(ALREADY_CHARGED)
                    .detail("settlement", command.settlement())
                    .detail("holds", goal.holdIds().size())
                    .detail("amount", goal.total())
                    .build());
            return message;
        });
    }

    /**
     * Validates the batch against what Market listed and sorts it by account.
     * @param command command to validate
     * @return the holds to charge, ordered so two batches cannot deadlock
     */
    private List<CoinHoldEntity> orderedBatch(CollectiveChargeCommand command) {
        if (command.size() > maxBatchSize) {
            throw new HoldCommandRejectedException(HoldRejectionReason.BATCH_TOO_LARGE,
                    "The batch lists " + command.size() + " holds and the limit is " + maxBatchSize, null);
        }
        List<CoinHoldEntity> holds = new ArrayList<>(command.size());
        BigDecimal expected = BigDecimal.ZERO;
        Instant now = clock.instant();
        for (UUID holdId : command.expectedHoldIds()) {
            CoinHoldEntity hold = holdRepository.findById(holdId)
                    .orElseThrow(() -> mismatch(HOLD + holdId + " does not exist"));
            requireChargeable(hold, command, now);
            holds.add(hold);
            expected = expected.add(hold.getAmount());
        }
        if (expected.compareTo(command.expectedTotalAmount()) != 0) {
            throw mismatch("The holds add up to " + expected + " and Market expected "
                    + command.expectedTotalAmount());
        }
        holds.sort(CHARGE_ORDER);
        return holds;
    }

    private void requireChargeable(CoinHoldEntity hold, CollectiveChargeCommand command, Instant now) {
        if (hold.getOrderType() != HoldOrderType.COLLECTIVE_PURCHASE) {
            throw mismatch(HOLD + hold.getId() + " is a " + hold.getOrderType() + ", not a contribution");
        }
        if (!command.orderId().equals(hold.getOrderId())) {
            throw mismatch(HOLD + hold.getId() + " belongs to another order");
        }
        if (hold.getStatus() != HoldStatus.PENDING) {
            throw mismatch(HOLD + hold.getId() + " is " + hold.getStatus() + ", not PENDING");
        }
        // The per-hold write refuses an expired hold too, but only once it is reached. Checking
        // the whole batch first means an expired contribution is rejected before any earlier one
        // is charged and rolled back.
        if (hold.isExpiredAt(now)) {
            throw mismatch(HOLD + hold.getId() + " expired at " + hold.getExpiresAt());
        }
    }

    /**
     * Charges one contribution, translating what Market can act on into a rejection.
     *
     * <p>Only those become a rejection: anything else is a technical failure and stays one,
     * instead of reaching Market as a business answer.</p>
     * @param context envelope data, for the audit line of a broken invariant
     * @param hold contribution to charge
     * @param command command being applied
     * @return the amount debited
     */
    private BigDecimal chargeOne(CollectiveChargeContext context, CoinHoldEntity hold,
                                 CollectiveChargeCommand command) {
        try {
            return collectiveCharge.chargeOne(hold.getId(), command.settlement());
        } catch (HoldNotFoundException | InvalidHoldStateException | InvalidHoldOrderTypeException changed) {
            // The hold moved between the unlocked read and its locked write. The order type cannot
            // change today (the column is not updatable and the pre-check reads it), but if it ever
            // could, it is still a set Market has to recalculate, not a retry that ends in the DLT.
            throw mismatch(HOLD + hold.getId() + " could not be charged: " + changed.getMessage(), changed);
        } catch (AccountNotFoundException missing) {
            // The account is not of this organization: the same answer as the single confirm.
            // Left technical it would reach the DLT and the goal would get no answer at all.
            throw new HoldCommandRejectedException(HoldRejectionReason.ACCOUNT_NOT_FOUND,
                    HOLD + hold.getId() + " could not be charged: " + missing.getMessage(), missing);
        } catch (NegativeBalanceDebitException brokenInvariant) {
            // Same invariant as the single confirm: a contribution only debits coins already
            // reserved, so a negative result means totalBalance >= reservedBalance was already
            // broken. Left technical it would retry three times, reach the DLT and leave the
            // goal with no answer at all, so it is answered like the single confirm. Written at
            // once, because this transaction rolls back and no hold is charged.
            auditLogger.recordNow(audit(context, AuditResult.CRITICAL)
                    .reference(command.orderId())
                    .reason(BROKEN_BALANCE_INVARIANT)
                    .detail("holdId", hold.getId())
                    .build());
            throw new HoldCommandRejectedException(HoldRejectionReason.INSUFFICIENT_BALANCE,
                    HOLD + hold.getId() + " could not be charged: "
                            + HoldCommandProcessor.BROKEN_BALANCE_REPLY_MESSAGE,
                    brokenInvariant);
        }
    }

    private static HoldCommandRejectedException mismatch(String detail) {
        return mismatch(detail, null);
    }

    private static HoldCommandRejectedException mismatch(String detail, Throwable cause) {
        return new HoldCommandRejectedException(HoldRejectionReason.HOLD_SET_MISMATCH, detail, cause);
    }

    private OutboxMessage confirmedMessage(CollectiveChargeContext context, CollectiveChargeCommand command,
                                           List<UUID> chargedIds, BigDecimal charged) {
        CollectivePurchaseConfirmedPayload payload = new CollectivePurchaseConfirmedPayload(
                context.eventId(), command.orderId(), command.courseCohortId(), command.settlement(),
                chargedIds, charged);
        return OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(command.orderId())
                .partitionKey(partitionKeyOf(command.courseCohortId(), command.orderId()))
                .eventType(CoinHoldEventType.COLLECTIVE_PURCHASE_CONFIRMED.name())
                .payload(json(payload))
                .build();
    }

    private OutboxMessage rejectionOf(CollectiveChargeContext context, CollectiveChargeCommand command,
                                      HoldCommandRejectedException rejection) {
        return rejectedMessage(context, command.orderId(), command.courseCohortId(), rejection);
    }

    private OutboxMessage rejectedMessage(CollectiveChargeContext context, String orderId,
                                          String courseCohortId, HoldCommandRejectedException rejection) {
        // Its own event type, not HOLD_REJECTED: the rejection is about a goal and not about one
        // contribution, so it carries no holdId, and Market resolves the goal by orderId, which
        // therefore travels in the payload and not only in the partition key.
        CollectivePurchaseRejectedPayload payload = new CollectivePurchaseRejectedPayload(
                context.eventId(), orderId, courseCohortId, rejection.getReason(), rejection.getMessage());
        // A command too malformed to read has no goal to route by; the eventId keeps the reply
        // on one partition without claiming to be an order.
        String routingId = Optional.ofNullable(orderId).orElseGet(context::eventId);
        OutboxMessage message = OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(routingId)
                .partitionKey(partitionKeyOf(courseCohortId, routingId))
                .eventType(CoinHoldEventType.COLLECTIVE_PURCHASE_REJECTED.name())
                .payload(json(payload))
                .build();
        // Inside the rejection transaction: written only if the reply commits too. The reference is
        // the order, absent when unreadable: the command's eventId is already a detail of the line.
        auditLogger.record(audit(context, AuditResult.REJECTED)
                .reference(orderId)
                .reason(rejection.getReason())
                .build());
        return message;
    }

    private static String partitionKeyOf(String courseCohortId, String orderId) {
        return Optional.ofNullable(courseCohortId)
                .map(cohort -> cohort + PARTITION_SEPARATOR + orderId)
                .orElse(orderId);
    }

    private static HoldCommandRejectedException asHoldRejection(CommandRejectedException rejection) {
        if (rejection instanceof HoldCommandRejectedException holdRejection) {
            return holdRejection;
        }
        throw new IllegalStateException("Unexpected rejection of a collective charge", rejection);
    }

    private static InboundCommand inbound(CollectiveChargeContext context) {
        return new InboundCommand(context.eventId(), context.eventType(), context.producer());
    }

    private void auditRedelivery(CollectiveChargeContext context, Outcome outcome) {
        if (outcome.isRedelivery()) {
            auditLogger.record(audit(context, AuditResult.DUPLICATE).build());
        }
    }

    private static AuditEvent.Builder audit(CollectiveChargeContext context, AuditResult result) {
        String producer = context.producer();
        AuditActor actor = producer.isBlank() ? AuditActor.system() : AuditActor.service(producer);
        return AuditEvent.of(AUDIT_ACTION, actor, result).detail("eventId", context.eventId());
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException unexpected) {
            throw new IllegalStateException("Could not serialize a collective charge reply", unexpected);
        }
    }
}
