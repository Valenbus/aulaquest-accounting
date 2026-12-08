package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryShieldAdjustmentService;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Spends and gives back the charge of the shield of a rectified attempt. The
 * registry of transitions says which shield the attempt reserved and which charges
 * are spent; each item is locked before it changes and the movement is recorded
 * with its revision.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class InventoryShieldAdjustmentServiceImpl implements InventoryShieldAdjustmentService {

    /** Registry of the transitions that a challenge causes on an item. */
    private final InventoryItemTransitionRepository transitionRepository;

    /** Items, read with a lock before they change. */
    private final InventoryItemRepository itemRepository;

    /** Records the movement of each item. */
    private final InventoryItemTransitionService transitions;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean isShieldSpent(UUID accountId, String challengeId) {
        return !spentShields(accountId, challengeId).isEmpty();
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int spendShieldCharge(UUID accountId, String challengeId, int revision) {
        for (UUID shieldId : sortedShields(accountId, challengeId)) {
            InventoryItemEntity shield = lockItem(shieldId);
            if (canBeSpent(shield, challengeId)) {
                ItemStatus before = shield.getStatus();
                shield.spendChargeForRectification(challengeId);
                transitions.recordRectificationSpent(shield, challengeId, before, revision);
                return -1;
            }
            log.info("Shield {} of attempt {} cannot be spent: status {}, {} charges left", shieldId,
                    challengeId, shield.getStatus(), shield.getRemainingUses());
        }
        return 0;
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int restoreShieldCharge(UUID accountId, String challengeId, int revision) {
        int restored = 0;
        for (UUID shieldId : spentShields(accountId, challengeId)) {
            InventoryItemEntity shield = lockItem(shieldId);
            if (shield.getStatus() == ItemStatus.REVOKED) {
                // A revoked item is terminal: its charge does not come back.
                log.info("Shield {} is REVOKED: its charge of attempt {} is not given back", shieldId,
                        challengeId);
                continue;
            }
            ItemStatus before = shield.getStatus();
            shield.restoreCharge();
            transitions.recordRectificationRestored(shield, challengeId, before, revision);
            restored++;
        }
        return restored;
    }

    // A shield with charges always saves the life, even if a
    // later attempt reserved it: no life lost with a shield in hand.
    private static boolean canBeSpent(InventoryItemEntity shield, String challengeId) {
        boolean free = shield.getStatus() == ItemStatus.AVAILABLE || shield.getStatus() == ItemStatus.EQUIPPED;
        boolean usable = free || shield.isReservedByAnother(challengeId);
        return usable && !shield.isTimeBased() && shield.getRemainingUses() > 0;
    }

    // The shields of the attempt that have a charge spent today, in a fixed order.
    private List<UUID> spentShields(UUID accountId, String challengeId) {
        List<UUID> shields = transitionRepository.findResolvedShieldItemIds(accountId, challengeId);
        return transitionRepository.findSpentItemIds(accountId, challengeId).stream()
                .filter(shields::contains).sorted().toList();
    }

    private List<UUID> sortedShields(UUID accountId, String challengeId) {
        return transitionRepository.findResolvedShieldItemIds(accountId, challengeId).stream().sorted().toList();
    }

    private InventoryItemEntity lockItem(UUID itemId) {
        return itemRepository.lockById(itemId)
                .orElseThrow(() -> new IllegalStateException("Item " + itemId + " of the registry is missing"));
    }
}
