package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldsExpiryExtendedPayload;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldExpiryExtensionService;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * HOLD_EXPIRY_EXTEND_REQUESTED, with the transactions, idempotency and
 * rejections of HoldCommandProcessor. It acts on every PENDING hold of an
 * order: its reply, HOLDS_EXPIRY_EXTENDED, lists holds and is keyed by
 * courseId:orderId, like a collective goal: the holds are of several
 * students.
 */
public class HoldExpiryExtensionProcessor {

    /** Transactions, idempotency, rejections and redelivery audit of the commands. */
    private final HoldCommandProcessor commands;
    /** Extension of the expiration of the holds of an order. */
    private final HoldExpiryExtensionService expiryExtension;
    /** Serializer of the reply payload. */
    private final ObjectMapper mapper;
    /** Audit trail of hold commands. */
    private final AuditLogger auditLogger;
    /** accounting.holds.commands, counted like the other commands. */
    private final CoinHoldMetrics metrics;

    /**
     * Wires the collaborators.
     * @param holdCommands transactions, idempotency and rejections of the commands
     * @param expiryExtensionService extension of the expiration of an order
     * @param objectMapper JSON serializer
     * @param audit writer of the audit line
     * @param holdMetrics coin hold metrics
     */
    public HoldExpiryExtensionProcessor(HoldCommandProcessor holdCommands,
                                        HoldExpiryExtensionService expiryExtensionService,
                                        ObjectMapper objectMapper, AuditLogger audit, CoinHoldMetrics holdMetrics) {
        this.commands = Objects.requireNonNull(holdCommands, "commands");
        this.expiryExtension = Objects.requireNonNull(expiryExtensionService, "expiryExtension");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
        this.metrics = Objects.requireNonNull(holdMetrics, "metrics");
    }

    /**
     * Processes a well-formed command. Returns normally for a success, a
     * rejection or a redelivery: acknowledge only after it returns.
     * @param context envelope data of the command
     * @param command command already validated for format
     */
    public void process(HoldCommandContext context, HoldExpiryExtendCommand command) {
        HoldRejectionTarget target = HoldRejectionTarget.ofOrder(command.courseId(), command.orderId());
        commands.processReplying(context, target, () -> attempt(context, command, target.partitionKey()));
    }

    private OutboxMessage attempt(HoldCommandContext context, HoldExpiryExtendCommand command,
                                  String partitionKey) {
        List<UUID> extended = expiryExtension
                .extendExpiry(command.courseId(), command.orderId(), command.newExpiresAt())
                .stream().map(CoinHoldEntity::getId).toList();
        OutboxMessage message = OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AggregateTopicResolver.AGGREGATE_COIN_HOLD)
                .aggregateId(command.orderId())
                .partitionKey(partitionKey)
                .eventType(CoinHoldEventType.HOLDS_EXPIRY_EXTENDED.name())
                .payload(json(new HoldsExpiryExtendedPayload(context.eventId(), command.orderId(), extended)))
                .build();
        // Inside the attempt transaction: written only if the reply commits too.
        auditLogger.record(HoldCommandProcessor.successAudit(context)
                .reference(command.orderId())
                .detail("reply", message.getEventType())
                .detail("courseId", command.courseId())
                .detail("expiresAt", command.newExpiresAt())
                .detail("holds", extended.size())
                .build());
        metrics.applied(context);
        return message;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Failed to serialize a coin hold reply", failure);
        }
    }
}
