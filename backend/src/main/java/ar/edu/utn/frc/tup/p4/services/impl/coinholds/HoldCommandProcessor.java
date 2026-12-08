package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldConfirmedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCreatedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldIncreasedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldStateException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldTtlException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyingCommand;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.time.Clock;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Hold commands over persona 8's CommandReplyProcessor, which owns the two transactions,
 * the idempotency and the resend of a saved reply.
 *
 * <p>This class supplies what is specific to holds: the hold transition, the reply of each
 * command, which domain exceptions are business rejections (answered HOLD_REJECTED, after
 * the attempt rolled back entirely, including balances, hold state and the idempotency
 * row) and where each rejection goes. Any other exception is a technical failure: it
 * propagates so the transport retries.</p>
 *
 * <p>Every outcome (applied, rejected, resent) leaves one audit line through AuditLogger,
 * written after the commit of its transaction. A broken invariant is written at once.</p>
 */
// Maps every declared rejection; the javadoc documents the transaction contract.
@SuppressWarnings({"PMD.CouplingBetweenObjects", "PMD.CommentSize"})
public class HoldCommandProcessor {

    /** Reason of the CRITICAL line: a confirm found totalBalance below reservedBalance. */
    private static final String BROKEN_BALANCE_INVARIANT = "TOTAL_BALANCE_BELOW_RESERVED";
    /**
     * Message of the reply to a broken balance invariant: the same one an insufficient balance
     * gets, so the internal detail stays in the log and never reaches Market (HTTP or Kafka).
     */
    static final String BROKEN_BALANCE_REPLY_MESSAGE = "Insufficient available balance";
    /** Routing key validated by AggregateTopicResolver; replies go to accounting.events. */
    private static final String AGGREGATE_TYPE = AggregateTopicResolver.AGGREGATE_COIN_HOLD;
    /** Separator of the studentId:courseId partition key. */
    private static final String PARTITION_SEPARATOR = ":";
    /**
     * Domain exceptions that are business rejections, with the reason they publish.
     * Matched with isInstance, so a future subclass keeps its reason.
     */
    private static final Map<Class<? extends RuntimeException>, HoldRejectionReason> REJECTIONS = Map.ofEntries(
            Map.entry(AccountNotFoundException.class, HoldRejectionReason.ACCOUNT_NOT_FOUND),
            Map.entry(AccountInactiveException.class, HoldRejectionReason.ACCOUNT_INACTIVE),
            Map.entry(HoldAlreadyExistsException.class, HoldRejectionReason.HOLD_ALREADY_EXISTS),
            Map.entry(HoldNotFoundException.class, HoldRejectionReason.HOLD_NOT_FOUND),
            Map.entry(InvalidHoldStateException.class, HoldRejectionReason.INVALID_HOLD_STATE),
            Map.entry(InsufficientBalanceException.class, HoldRejectionReason.INSUFFICIENT_BALANCE),
            Map.entry(NegativeBalanceDebitException.class, HoldRejectionReason.INSUFFICIENT_BALANCE),
            Map.entry(InvalidAmountException.class, HoldRejectionReason.INVALID_AMOUNT),
            Map.entry(InvalidHoldOrderTypeException.class, HoldRejectionReason.INVALID_ORDER_TYPE),
            Map.entry(InvalidHoldTtlException.class, HoldRejectionReason.INVALID_TTL),
            Map.entry(InvalidHoldExpirationException.class, HoldRejectionReason.INVALID_TTL));

    /** Transactions, idempotency and replies of the commands (persona 8). */
    private final CommandReplyProcessor commandReplies;
    /** Hold transitions. */
    private final HoldTransactionService holdService;
    /** Read-only lookup of a hold to key its rejection by student. */
    private final CoinHoldRepository holdRepository;
    /** Serializer of the reply payloads. */
    private final ObjectMapper mapper;
    /** Time source for updatedAt and releasedAt, shared with the hold service. */
    private final Clock clock;
    /** Audit trail of hold commands. */
    private final AuditLogger auditLogger;
    /** accounting.holds.commands, counted with the same outcomes as the audit line. */
    private final CoinHoldMetrics metrics;

    /**
     * Wires the collaborators.
     * @param commandReplyProcessor transactions, idempotency and replies of the commands
     * @param holdTransactionService hold transitions
     * @param coinHoldRepository read-only hold lookup
     * @param objectMapper JSON serializer
     * @param time time source shared with the hold service
     * @param audit writer of the audit line
     * @param holdMetrics coin hold metrics
     */
    public HoldCommandProcessor(CommandReplyProcessor commandReplyProcessor,
                                HoldTransactionService holdTransactionService,
                                CoinHoldRepository coinHoldRepository, ObjectMapper objectMapper, Clock time,
                                AuditLogger audit, CoinHoldMetrics holdMetrics) {
        this.commandReplies = Objects.requireNonNull(commandReplyProcessor, "commandReplies");
        this.holdService = Objects.requireNonNull(holdTransactionService, "holdService");
        this.holdRepository = Objects.requireNonNull(coinHoldRepository, "holdRepository");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
        this.clock = Objects.requireNonNull(time, "clock");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
        this.metrics = Objects.requireNonNull(holdMetrics, "metrics");
    }

    /**
     * Processes a well-formed command. Returns normally for a success, a rejection or a
     * redelivery; the consumption can be acknowledged only after it returns.
     * @param context envelope data of the command
     * @param command command already validated for format
     */
    public void process(HoldCommandContext context, HoldCommand command) {
        auditRedelivery(context, commandReplies.process(inbound(context), new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                return attempt(context, command).message();
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                return commandRejectionOf(context, command, asHoldRejection(rejection));
            }
        }));
    }

    /**
     * Runs a command that is not about one hold (it acts on an order) with the same
     * transactions, idempotency, rejections and redelivery audit as the others.
     * The attempt builds its reply and writes its own success line.
     * @param context envelope data of the command
     * @param target where a rejection row goes
     * @param attempt business change and reply, inside the attempt transaction
     */
    void processReplying(HoldCommandContext context, HoldRejectionTarget target, Supplier<OutboxMessage> attempt) {
        auditRedelivery(context, commandReplies.process(inbound(context), new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                try {
                    return attempt.get();
                } catch (RuntimeException failure) {
                    throw asRejection(failure);
                }
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                return rejectionOf(context, target, asHoldRejection(rejection));
            }
        }));
    }

    /**
     * Starts the success audit line of a command, as the other commands write it.
     * @param context envelope data of the command
     * @return the builder, for the fields of the command
     */
    static AuditEvent.Builder successAudit(HoldCommandContext context) {
        return audit(context, AuditResult.SUCCESS);
    }

    /**
     * Records a rejection in its own transaction: HOLD_REJECTED in the outbox and as saved
     * reply, or the saved reply resent if another delivery already resolved the command.
     * @param context envelope data of the command
     * @param target where the rejection row goes
     * @param rejection reason and detail to publish
     */
    public void reject(HoldCommandContext context, HoldRejectionTarget target,
                       HoldCommandRejectedException rejection) {
        auditRedelivery(context, commandReplies.reject(inbound(context),
                () -> rejectionOf(context, target, rejection)));
    }

    /**
     * Builds HOLD_REJECTED inside the rejection transaction; the processor writes and saves it.
     * @param context envelope data of the command
     * @param target where the rejection row goes
     * @param rejection reason and detail to publish
     * @return the rejection reply
     */
    private OutboxMessage rejectionOf(HoldCommandContext context, HoldRejectionTarget target,
                                      HoldCommandRejectedException rejection) {
        HoldRejectedPayload payload = new HoldRejectedPayload(context.eventId(), target.holdId(),
                rejection.getReason(), rejection.getMessage());
        OutboxMessage message = OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(target.aggregateId())
                .partitionKey(partitionKeyOf(target))
                .eventType(CoinHoldEventType.HOLD_REJECTED.name())
                .payload(json(payload))
                .build();
        // Inside the rejection transaction: written only if the reply commits too.
        auditLogger.record(audit(context, AuditResult.REJECTED)
                .reference(target.holdId())
                .reason(rejection.getReason())
                .detail("aggregateId", target.aggregateId())
                .build());
        metrics.rejected(context, rejection.getReason());
        return message;
    }

    /**
     * HOLD_REJECTED of a command. An AI credits purchase refused for lack of coins also leaves its
     * hold recorded as released, in the same rejection transaction, so LLM can prove by order that
     * nothing was retained and return the credits it reserved.
     * @param context envelope data of the command
     * @param command command that was rejected
     * @param rejection business rejection
     * @return the rejection reply
     */
    private OutboxMessage commandRejectionOf(HoldCommandContext context, HoldCommand command,
                                             HoldCommandRejectedException rejection) {
        // Only a real shortfall: a broken balance invariant (NegativeBalanceDebitException) shares the
        // INSUFFICIENT_BALANCE reason but is not a refused purchase. The row keeps the order's slot
        // (uq_coin_holds_account_order): Market never re-sends a create for a rejected order, a new
        // purchase gets a new order id (an equal command id replays the saved reply).
        if (command instanceof HoldCommand.Create create
                && rejection.getReason() == HoldRejectionReason.INSUFFICIENT_BALANCE
                && rejection.getCause() instanceof InsufficientBalanceException) {
            holdService.recordRejectedPurchase(create.studentId(), create.courseId(), create.orderId(),
                    create.orderType(), create.amount(), create.reference());
        }
        return rejectionOf(context, targetOf(command), rejection);
    }

    private static HoldCommandRejectedException asHoldRejection(CommandRejectedException rejection) {
        if (rejection instanceof HoldCommandRejectedException holdRejection) {
            return holdRejection;
        }
        throw new IllegalStateException("Unexpected rejection of a hold command", rejection);
    }

    /**
     * HOLD_REJECTED of a command, built as the asynchronous path builds it.
     * @param context envelope data of the command
     * @param command command that was rejected
     * @param rejection business rejection
     * @return the rejection reply
     */
    OutboxMessage rejectionReply(HoldCommandContext context, HoldCommand command,
                                 CommandRejectedException rejection) {
        return commandRejectionOf(context, command, asHoldRejection(rejection));
    }

    /**
     * What an attempt changed and the reply it built, for the synchronous path.
     * @param hold the hold after the transition
     * @param message the success reply
     */
    record AttemptResult(CoinHoldEntity hold, OutboxMessage message) {
    }

    /**
     * Applies a command inside the attempt transaction, with its audit line and metric.
     * @param context envelope data of the command
     * @param command command to apply
     * @return the changed hold and its success reply
     */
    AttemptResult attempt(HoldCommandContext context, HoldCommand command) {
        CoinHoldEntity hold;
        try {
            hold = execute(command);
        } catch (NegativeBalanceDebitException brokenInvariant) {
            // Reservations never exceed the total: the write found reservedBalance above
            // totalBalance, or a confirm left the balance negative, so the invariant was already broken.
            // Written at once: this transaction rolls back. The command is still answered
            // HOLD_REJECTED/INSUFFICIENT_BALANCE and the hold stays PENDING.
            auditLogger.recordNow(audit(context, AuditResult.CRITICAL)
                    .reference(targetOf(command).aggregateId())
                    .reason(BROKEN_BALANCE_INVARIANT)
                    .build());
            throw new HoldCommandRejectedException(HoldRejectionReason.INSUFFICIENT_BALANCE,
                    BROKEN_BALANCE_REPLY_MESSAGE, brokenInvariant);
        } catch (RuntimeException failure) {
            throw asRejection(failure);
        }
        OutboxMessage message = successOf(context.eventId(), command, hold);
        // Inside the attempt transaction: written only if the reply commits too.
        auditLogger.record(audit(context, AuditResult.SUCCESS)
                .accountId(hold.getAccountId())
                .reference(hold.getId())
                .detail("reply", message.getEventType())
                .detail("orderId", hold.getOrderId())
                .detail("amount", hold.getAmount())
                .detail("status", hold.getStatus())
                .build());
        metrics.applied(context);
        return new AttemptResult(hold, message);
    }

    private CoinHoldEntity execute(HoldCommand command) {
        return switch (command) {
            case HoldCommand.Create create -> holdService.createHold(create.studentId(), create.courseId(),
                    create.orderId(), create.orderType(), create.amount(), create.ttlSeconds(),
                    create.reference());
            case HoldCommand.Increase increase -> holdService.increaseHold(increase.holdId(),
                    increase.newTotalAmount());
            case HoldCommand.Confirm confirm -> holdService.confirmHold(confirm.holdId(), confirm.settlement());
            case HoldCommand.Release release -> holdService.releaseHold(release.holdId(), release.releaseReason());
        };
    }

    /**
     * Turns a declared business exception into a rejection; anything else stays technical.
     * @param failure exception thrown by the hold transition
     * @return the rejection to throw, so the attempt transaction rolls back
     */
    static RuntimeException asRejection(RuntimeException failure) {
        for (Map.Entry<Class<? extends RuntimeException>, HoldRejectionReason> rejection : REJECTIONS.entrySet()) {
            if (rejection.getKey().isInstance(failure)) {
                return new HoldCommandRejectedException(rejection.getValue(), failure.getMessage(), failure);
            }
        }
        return failure;
    }

    private OutboxMessage successOf(String correlationId, HoldCommand command, CoinHoldEntity hold) {
        Object payload = switch (command) {
            case HoldCommand.Create ignored -> new HoldCreatedPayload(correlationId, hold.getId(),
                    hold.getStudentId(), hold.getCourseId(), hold.getOrderId(), hold.getOrderType(),
                    hold.getAmount(), hold.getStatus(), hold.getExpiresAt(), hold.getCreatedDatetime(),
                    hold.getCreatedDatetime());
            case HoldCommand.Increase ignored -> new HoldIncreasedPayload(correlationId, hold.getId(),
                    hold.getStudentId(), hold.getCourseId(), hold.getOrderId(), hold.getOrderType(),
                    hold.getAmount(), hold.getStatus(), hold.getExpiresAt(), clock.instant());
            case HoldCommand.Confirm ignored -> new HoldConfirmedPayload(correlationId, hold.getId(),
                    hold.getStudentId(), hold.getCourseId(), hold.getOrderId(), hold.getAmount(),
                    hold.getOrderType());
            case HoldCommand.Release ignored -> new HoldReleasedPayload(correlationId, hold.getId(),
                    hold.getStudentId(), hold.getCourseId(), hold.getOrderId(), hold.getOrderType(),
                    hold.getAmount(), hold.getStatus(), hold.getReleaseReason(), clock.instant());
        };
        return OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(hold.getId().toString())
                .partitionKey(hold.getStudentId() + PARTITION_SEPARATOR + hold.getCourseId())
                .eventType(successTypeOf(command).name())
                .payload(json(payload))
                .build();
    }

    private static CoinHoldEventType successTypeOf(HoldCommand command) {
        return switch (command) {
            case HoldCommand.Create ignored -> CoinHoldEventType.HOLD_CREATED;
            case HoldCommand.Increase ignored -> CoinHoldEventType.HOLD_INCREASED;
            case HoldCommand.Confirm ignored -> CoinHoldEventType.HOLD_CONFIRMED;
            case HoldCommand.Release ignored -> CoinHoldEventType.HOLD_RELEASED;
        };
    }

    private static HoldRejectionTarget targetOf(HoldCommand command) {
        return switch (command) {
            case HoldCommand.Create create -> new HoldRejectionTarget(null, create.orderId(),
                    create.studentId() + PARTITION_SEPARATOR + create.courseId());
            case HoldCommand.Increase increase -> holdTarget(increase.holdId());
            case HoldCommand.Confirm confirm -> holdTarget(confirm.holdId());
            case HoldCommand.Release release -> holdTarget(release.holdId());
        };
    }

    private static HoldRejectionTarget holdTarget(UUID holdId) {
        return new HoldRejectionTarget(holdId.toString(), holdId.toString(), null);
    }

    private String partitionKeyOf(HoldRejectionTarget target) {
        if (target.partitionKey() != null) {
            return target.partitionKey();
        }
        return holdRepository.findById(UUID.fromString(target.holdId()))
                .map(hold -> hold.getStudentId() + PARTITION_SEPARATOR + hold.getCourseId())
                .orElse(target.aggregateId());
    }

    static InboundCommand inbound(HoldCommandContext context) {
        return new InboundCommand(context.eventId(), context.commandType().name(), context.producer());
    }

    final void auditRedelivery(HoldCommandContext context, Outcome outcome) {
        if (outcome.isRedelivery()) {
            auditLogger.record(audit(context, AuditResult.DUPLICATE).build());
            metrics.duplicate(context);
        }
    }

    // A request_id reused by another request is a rejection of the new one, not a redelivery.
    final void auditConflict(HoldCommandContext context) {
        auditLogger.record(audit(context, AuditResult.REJECTED)
                .reason(ApiErrorCode.REQUEST_ID_CONFLICT)
                .build());
        metrics.conflict(context);
    }

    /**
     * Starts the audit line of a command: its action, the service that sent it and its eventId.
     * @param context envelope data of the command
     * @param result how the command ended
     * @return the builder, for the fields of each outcome
     */
    private static AuditEvent.Builder audit(HoldCommandContext context, AuditResult result) {
        String producer = context.producer();
        AuditActor actor = producer.isBlank() ? AuditActor.system() : AuditActor.service(producer);
        return AuditEvent.of(actionOf(context.commandType()), actor, result)
                .detail("eventId", context.eventId());
    }

    private static String actionOf(CoinHoldCommandType type) {
        return switch (type) {
            case HOLD_CREATE_REQUESTED -> "HOLD_CREATE";
            case HOLD_INCREASE_REQUESTED -> "HOLD_INCREASE";
            case HOLD_CONFIRM_REQUESTED -> "HOLD_CONFIRM";
            case HOLD_RELEASE_REQUESTED -> "HOLD_RELEASE";
            case HOLD_EXPIRY_EXTEND_REQUESTED -> "HOLD_EXPIRY_EXTEND";
        };
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to serialize a coin hold reply", failure);
        }
    }
}
