package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundEventType;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectedPayload;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundedPayload;
import ar.edu.utn.frc.tup.p4.exceptions.coins.PurchaseRefundRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.CommandRejectedException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.PurchaseRefundService;
import ar.edu.utn.frc.tup.p4.services.coins.PurchaseRefundService.Refund;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundCommand;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyingCommand;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Answers PURCHASE_REFUND_REQUESTED (#435) through {@link CommandReplyProcessor}: the refund, its
 * reply and its audit line in one transaction, a rejection in another one, and a repeated command
 * answered with its saved reply. The metric is counted once the reply committed.
 */
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class PurchaseRefundProcessor {

    /** Audit action of a refund, its rejection and its repetitions. */
    static final String AUDIT_ACTION = "PURCHASE_REFUNDED";

    /** Reason of the audit line of an order refunded before. */
    static final String ALREADY_REFUNDED = "ALREADY_REFUNDED";

    /** Aggregate of every coin-hold message: the reply is about a hold. */
    private static final String AGGREGATE_TYPE = AggregateTopicResolver.AGGREGATE_COIN_HOLD;

    /** Separator of the studentId:courseId partition key. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Transactions, idempotency and saved replies. */
    private final CommandReplyProcessor commandReplies;

    /** The refund itself; joins the transaction of the attempt. */
    private final PurchaseRefundService refunds;

    /** Serializes the payload of the reply. */
    private final ObjectMapper mapper;

    /** Writes the audit line of each answer. */
    private final AuditLogger auditLogger;

    /** Counts each answer after its commit. */
    private final PurchaseRefundMetrics metrics;

    /**
     * Wires the collaborators.
     * @param commandReplyProcessor transactions, idempotency and saved replies
     * @param refundService the refund itself
     * @param objectMapper serializes the payload of the reply
     * @param logger writes the audit line
     * @param refundMetrics counts each answer
     */
    public PurchaseRefundProcessor(CommandReplyProcessor commandReplyProcessor, PurchaseRefundService refundService,
                                   ObjectMapper objectMapper, AuditLogger logger, PurchaseRefundMetrics refundMetrics) {
        this.commandReplies = Objects.requireNonNull(commandReplyProcessor, "commandReplies");
        this.refunds = Objects.requireNonNull(refundService, "refunds");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
        this.auditLogger = Objects.requireNonNull(logger, "auditLogger");
        this.metrics = Objects.requireNonNull(refundMetrics, "metrics");
    }

    /**
     * Processes one refund command. Returns normally once it is applied, rejected or already
     * answered: only then can the offset be acknowledged.
     * @param command command with a readable identity
     * @return how it ended
     */
    public Outcome process(PurchaseRefundCommand command) {
        AtomicReference<Refund> applied = new AtomicReference<>();
        AtomicReference<PurchaseRefundRejectionReason> rejected = new AtomicReference<>();
        Outcome outcome = commandReplies.process(inbound(command), new ReplyingCommand() {
            @Override
            public OutboxMessage apply() {
                Refund refund = refunds.refund(command);
                applied.set(refund);
                return refunded(command, refund);
            }

            @Override
            public OutboxMessage rejectionReply(CommandRejectedException rejection) {
                PurchaseRefundRejectionReason reason = reasonOf(rejection);
                rejected.set(reason);
                return rejectedMessage(command, reason);
            }
        });
        count(command, outcome, applied.get(), rejected.get());
        return outcome;
    }

    /**
     * Answers a command that ran out of retries and is already in the Dead Letter Topic, so the
     * order does not wait forever: PURCHASE_REFUND_REJECTED with TECHNICAL_FAILURE. The refund is
     * one transaction, so nothing was refunded. If an attempt did commit before the failure, the
     * saved reply is resent instead of this rejection.
     * @param command command with a readable identity
     * @return REJECTED, or the redelivery of the saved reply
     */
    public Outcome rejectAfterRetries(PurchaseRefundCommand command) {
        Outcome outcome = commandReplies.reject(inbound(command),
                () -> rejectedMessage(command, PurchaseRefundRejectionReason.TECHNICAL_FAILURE));
        count(command, outcome, null, PurchaseRefundRejectionReason.TECHNICAL_FAILURE);
        return outcome;
    }

    private void count(PurchaseRefundCommand command, Outcome outcome, Refund refund,
                       PurchaseRefundRejectionReason reason) {
        if (outcome.isRedelivery()) {
            auditLogger.record(audit(command, AuditResult.DUPLICATE).build());
            metrics.resent();
        } else if (outcome == Outcome.REJECTED) {
            metrics.rejected(reason);
        } else if (refund.alreadyRefunded()) {
            metrics.alreadyRefunded();
        } else {
            metrics.refunded();
        }
    }

    private OutboxMessage refunded(PurchaseRefundCommand command, Refund refund) {
        PurchaseRefundedPayload payload = new PurchaseRefundedPayload(command.eventId(), command.orderId(),
                command.holdId(), command.studentId(), command.courseId(), refund.reversal().getAmount(),
                refund.reversal().getId(), refund.original().getId());
        AuditEvent.Builder line = audit(command, refund.alreadyRefunded() ? AuditResult.DUPLICATE : AuditResult.SUCCESS)
                .accountId(refund.original().getAccountId())
                .reference(command.orderId())
                .detail("holdId", command.holdId())
                .detail("entryId", refund.reversal().getId())
                .detail("amount", refund.reversal().getAmount());
        if (refund.alreadyRefunded()) {
            line.reason(ALREADY_REFUNDED);
        }
        llmOrderStatus(command).ifPresent(status -> line.detail("llmOrderStatus", status));
        // Inside the attempt transaction: written only if the reply commits too.
        auditLogger.record(line.build());
        return message(command, PurchaseRefundEventType.PURCHASE_REFUNDED, payload);
    }

    private OutboxMessage rejectedMessage(PurchaseRefundCommand command, PurchaseRefundRejectionReason reason) {
        PurchaseRefundRejectedPayload payload = new PurchaseRefundRejectedPayload(command.eventId(),
                command.orderId(), command.holdId(), reason);
        auditLogger.record(audit(command, AuditResult.REJECTED)
                .reference(command.orderId())
                .reason(reason)
                .detail("holdId", command.holdId())
                .build());
        return message(command, PurchaseRefundEventType.PURCHASE_REFUND_REJECTED, payload);
    }

    private OutboxMessage message(PurchaseRefundCommand command, PurchaseRefundEventType type, Object payload) {
        return OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AGGREGATE_TYPE)
                .aggregateId(command.holdId().toString())
                .partitionKey(command.studentId() + PARTITION_SEPARATOR + command.courseId())
                .eventType(type.name())
                .payload(json(payload))
                .build();
    }

    private static Optional<String> llmOrderStatus(PurchaseRefundCommand command) {
        JsonNode status = command.llmOrderStatus();
        return status != null && status.isTextual() ? Optional.of(status.asText())
                : Optional.empty();
    }

    private static PurchaseRefundRejectionReason reasonOf(CommandRejectedException rejection) {
        if (rejection instanceof PurchaseRefundRejectedException refundRejection) {
            return refundRejection.getReason();
        }
        throw new IllegalStateException("Unexpected rejection of a purchase refund", rejection);
    }

    private static InboundCommand inbound(PurchaseRefundCommand command) {
        return new InboundCommand(command.eventId(), command.eventType(), command.producer());
    }

    private static AuditEvent.Builder audit(PurchaseRefundCommand command, AuditResult result) {
        return AuditEvent.of(AUDIT_ACTION, AuditActor.service(command.producer()), result)
                .detail("eventId", command.eventId());
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException unexpected) {
            throw new IllegalStateException("Could not serialize a purchase refund reply", unexpected);
        }
    }
}
