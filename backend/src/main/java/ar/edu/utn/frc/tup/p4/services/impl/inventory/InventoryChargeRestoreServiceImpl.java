package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryChargeRestoreService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gives back the charges of a reversed attempt. The registry of transitions
 * says which items spent a charge; each one is locked, gets one charge back
 * and is recorded as CHARGE_RESTORED. The unique key of the registry makes a
 * second give-back of the same item and attempt impossible.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryChargeRestoreServiceImpl implements InventoryChargeRestoreService {

    /** Audit action of a charge that came back. */
    static final String AUDIT_ACTION = "ITEM_CHARGE_RESTORED";

    /** Registry of the transitions that a challenge causes on an item. */
    private final InventoryItemTransitionRepository transitionRepository;

    /** Items, read with a lock before they change. */
    private final InventoryItemRepository itemRepository;

    /** Records the CHARGE_RESTORED of each item. */
    private final InventoryItemTransitionService transitions;

    /** The only writer of the audit log. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findSpentChargeItemIds(UUID accountId, String challengeId) {
        return transitionRepository.findSpentItemIds(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> findClosureSpentChargeItemIds(UUID accountId, String challengeId) {
        return transitionRepository.findClosureSpentItemIds(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean anyChargeRestored(UUID accountId, String challengeId) {
        return !transitionRepository.findRestoredItemIds(accountId, challengeId).isEmpty();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int restoreChargesForChallenge(UUID accountId, String challengeId, UUID actorId, ActorRole actorRole) {
        int restored = 0;
        for (UUID itemId : transitionRepository.findSpentItemIds(accountId, challengeId).stream().sorted().toList()) {
            InventoryItemEntity item = lockItem(itemId);
            if (item.getStatus() == ItemStatus.REVOKED) {
                // A revoked item is terminal: its charge does not come back (coins and life do).
                log.info("Item {} is REVOKED: its charge of attempt {} is not given back", itemId, challengeId);
                continue;
            }
            if (item.isTimeBased()) {
                // Never spends a charge (D5, #447), so the registry does not list it: defensive.
                log.warn("Item {} is time based: it has no charge of attempt {} to give back", itemId, challengeId);
                continue;
            }
            ItemStatus before = item.getStatus();
            item.restoreCharge();
            transitions.recordRestored(item, challengeId, before);
            auditLogger.record(AuditEvent.of(AUDIT_ACTION, AuditActor.user(actorId.toString(), actorRole.name()),
                            AuditResult.SUCCESS)
                    .accountId(accountId)
                    .reference(challengeId)
                    .detail("itemInstanceId", item.getId())
                    .detail("remainingUses", item.getRemainingUses())
                    .build());
            restored++;
        }
        return restored;
    }

    private InventoryItemEntity lockItem(UUID itemId) {
        return itemRepository.lockById(itemId)
                .orElseThrow(() -> new IllegalStateException("Item " + itemId + " of the registry is missing"));
    }
}
