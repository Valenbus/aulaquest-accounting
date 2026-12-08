package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConsumedReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryExpirationService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * Ends a time based item whose time passed, inside the job's per-item
 * transaction. The account is locked before the item, like every inventory
 * write, and the item is read again under that lock: a reservation or a
 * revocation may have won it. Charges are never touched (D5, #447).
 */
@RequiredArgsConstructor
public class InventoryExpirationServiceImpl implements InventoryExpirationService {

    /** Person 1's account access, for the account-first lock. */
    private final AccountAccessService accounts;
    /** Inventory repository; enforces the writable transaction boundary. */
    private final InventoryItemRepository items;
    /** Item ledger: records the expiry. */
    private final InventoryItemTransitionService transitions;
    /** Outbox of ITEM_CONSUMED, written in the same transaction. */
    private final OutboxEventPort outbox;
    /** Common mapper: it writes the payload in snake_case. */
    private final ObjectMapper objectMapper;
    /** Line with the expired item and its account. */
    private final AuditLogger auditLogger;
    /** Time source of the expiry cut and instant. */
    private final Clock clock;

    /** {@inheritDoc} */
    @Override
    public boolean expireItem(UUID itemId) {
        // Read without a lock only to learn the account, which is always locked first.
        Optional<InventoryItemEntity> unlocked = items.findById(itemId);
        if (unlocked.isEmpty()) {
            return false;
        }
        // No requireActive: a time that passed ends the item even if the account was
        // unenrolled; the unenrollment leaves its items AVAILABLE and inactive.
        // An item of any organization: its own is learned here (#590).
        StudentAccount account = OrganizationContext.withoutOrganization(
                () -> accounts.lockById(unlocked.get().getAccountId()));
        // The job lists items of every organization: each one expires in the
        // organization of its account.
        try (OrganizationContext.Scope ignored = OrganizationContext.open(account.getOrganizationId())) {
            return expireLocked(itemId, account);
        }
    }

    private boolean expireLocked(UUID itemId, StudentAccount account) {
        Instant now = clock.instant();
        Optional<InventoryItemEntity> locked = items.lockById(itemId);
        if (locked.isEmpty()) {
            return false;
        }
        InventoryItemEntity item = locked.get();
        ItemStatus before = item.getStatus();
        boolean stillOpen = before == ItemStatus.AVAILABLE || before == ItemStatus.EQUIPPED;
        // INV-01: un item inactivo (la baja de su cuenta lo marca asi) vence igual, por la
        // misma regla que no exige la cuenta activa: el tiempo paso igual.
        if (!stillOpen || !item.isExpiredAt(now)) {
            return false;
        }
        item.expire(now);
        transitions.recordExpired(item, before);
        outbox.append(InventoryConsumedEvents.message(objectMapper, item, account.getKey().studentId(),
                account.getKey().courseCohortId(), null, ItemConsumedReason.EXPIRED));
        // record: the line goes out with this item's commit, never if it rolls back.
        auditLogger.record(InventoryAuditEvents.expired(account.getAccountId(), item, before));
        return true;
    }
}
