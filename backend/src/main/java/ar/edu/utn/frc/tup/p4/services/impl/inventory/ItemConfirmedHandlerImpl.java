package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Idempotent handler of ITEM_CONFIRMED. Registers the message once and skips
 * duplicates; the item service runs only on the first delivery. The credited
 * item leaves one audit line, written with the commit of the message.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public class ItemConfirmedHandlerImpl implements ItemConfirmedHandler {

    /** Idempotency mirror of person 8. */
    private final ProcessedEventRepository idempotencyPort;
    /** Item creation service. */
    private final InventoryItemService itemService;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /**
     * {@inheritDoc}
     * <p>Opens the message transaction: the idempotency and outbox ports are
     * MANDATORY and nothing upstream (Kafka listener, common dispatcher) opens
     * one. Registration and business change commit or roll back together.
     */
    // READ COMMITTED: the item service locks keys that do not exist yet and then
    // inserts. In REPEATABLE READ those reads take gap locks, and confirmations
    // of different accounts (the common listener runs several threads) deadlock.
    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void handle(String eventId, String eventType, String sourceService, ItemConfirmed confirmed) {
        int registered = idempotencyPort.registerIfAbsent(eventId, eventType, sourceService);
        if (registered == 0) {
            return;
        }
        ItemCreditResult result = itemService.creditItem(eventId, confirmed);
        // record: the line goes out with the commit; a rolled back credit leaves none.
        auditLogger.record(InventoryAuditEvents.credit(sourceService, eventId, result));
    }
}
