package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryEventType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;

/**
 * {@inheritDoc}
 * <p>Same shape as the rejection of a liquidation: the transaction is a new one
 * ({@code PROPAGATION_REQUIRES_NEW}) because the credit attempt rolled back, and the outbox and
 * idempotency ports only work inside a transaction.
 */
@SuppressWarnings("PMD.CommentSize")
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public final class ItemCreditFailureReporterImpl implements ItemCreditFailureReporter {

    /** The outbox only knows the aggregates of the module; the order is routed like an item. */
    private static final String AGGREGATE_TYPE = "INVENTORY_ITEM";
    /** Same separator as the partition key of every inventory event. */
    private static final String PARTITION_SEPARATOR = ":";
    /** Short explanation Market can log; it carries no internal detail. */
    private static final Map<ItemCreditFailureReason, String> MESSAGES = Map.of(
            ItemCreditFailureReason.ACCOUNT_NOT_FOUND, "The student has no account in the course",
            ItemCreditFailureReason.ACCOUNT_INACTIVE, "The account of the student is inactive",
            ItemCreditFailureReason.INVALID_ITEM, "The item data cannot be stored",
            ItemCreditFailureReason.UNSUPPORTED_ITEM_MODE, "Time-based items are not supported (no longer sent)",
            ItemCreditFailureReason.ORDER_REVOKED, "The order was revoked before the item arrived",
            ItemCreditFailureReason.ORDER_ITEM_MISMATCH, "The order was already credited with another item",
            ItemCreditFailureReason.TECHNICAL_FAILURE,
            "Technical failure: nothing was credited, send the confirmation again");

    /** Opens the transaction of the answer. */
    private final PlatformTransactionManager transactionManager;
    /** Makes the answer happen once per incoming message. */
    private final ProcessedEventRepository idempotencyPort;
    /** Writes the answer in the same transaction. */
    private final OutboxEventPort outboxPort;
    /** Common mapper: it writes the payload in snake_case. */
    private final ObjectMapper objectMapper;
    /** Audit line of the failed credit. */
    private final AuditLogger auditLogger;
    /** Credit counter. */
    private final InventoryMetrics metrics;
    /** Finds the account of the order without locking it. */
    private final InventoryAccountPort accountPort;
    /** Reads the instance an order already credited. */
    private final InventoryItemRepository itemRepository;

    @Override
    public void report(String eventId, String incomingType, String sourceService, ItemConfirmed confirmed,
                       ItemCreditFailureReason reason) {
        requiresNew().executeWithoutResult(status -> {
            // The incoming id first: its own registration rolled back with the credit, and a
            // redelivery must not credit an order Market already cancelled (#521, MSG-05).
            if (idempotencyPort.registerIfAbsent(eventId, incomingType, sourceService) == 0) {
                return;
            }
            write(eventId, sourceService, confirmed, reason);
        });
    }

    @Override
    public void reportTechnicalFailure(String eventId, String sourceService, ItemConfirmed confirmed) {
        // The incoming eventId is not registered: the same message can be evaluated again.
        // READ COMMITTED: the order lock read would take gap locks in REPEATABLE READ.
        TransactionTemplate readCommitted = requiresNew();
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        readCommitted.executeWithoutResult(status -> {
            if (isCredited(confirmed)) {
                log.warn("Not answering ITEM_CONFIRMED {}: order {} is already credited", eventId,
                        confirmed.orderId());
                return;
            }
            write(eventId, sourceService, confirmed, ItemCreditFailureReason.TECHNICAL_FAILURE);
        });
    }

    // Same account and order lookup, and same lock, as the credit attempt, so a credit in
    // flight is waited for. With no account the order cannot be credited.
    private boolean isCredited(ItemConfirmed confirmed) {
        return accountPort.findOptionalByKey(confirmed.studentId(), confirmed.courseCohortId())
                .flatMap(account -> itemRepository.lockByAccountIdAndOrderId(account.getAccountId(),
                        confirmed.orderId()))
                .isPresent();
    }

    private TransactionTemplate requiresNew() {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return requiresNew;
    }

    private void write(String eventId, String sourceService, ItemConfirmed confirmed,
                       ItemCreditFailureReason reason) {
        String eventType = InventoryEventType.ITEM_CREDIT_FAILED.name();
        String answerId = InventoryEventIds.of(eventType, eventId);
        if (idempotencyPort.registerIfAbsent(answerId, eventType, sourceService) == 0) {
            return;
        }
        outboxPort.append(new OutboxMessage(answerId, AGGREGATE_TYPE, confirmed.orderId(),
                confirmed.studentId() + PARTITION_SEPARATOR + confirmed.courseCohortId(), eventType,
                serialize(new ItemCreditFailedPayload(confirmed.studentId(), confirmed.courseCohortId(),
                        confirmed.orderId(), reason.name(), MESSAGES.get(reason)))));
        auditLogger.record(InventoryAuditEvents.creditFailed(sourceService, eventId, confirmed, reason));
        metrics.creditRejected();
    }

    private String serialize(ItemCreditFailedPayload payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize ITEM_CREDIT_FAILED", e);
        }
    }
}
