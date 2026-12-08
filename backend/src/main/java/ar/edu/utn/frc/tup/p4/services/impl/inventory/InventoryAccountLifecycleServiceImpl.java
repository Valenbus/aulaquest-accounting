package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * Account-wide inventory changes. There is no flag on this bean. The lock
 * methods of its repository require a writable transaction: the change
 * commits or rolls back with the caller, and so does the record of each
 * item released from a challenge.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class InventoryAccountLifecycleServiceImpl implements InventoryAccountLifecycleService {

    /** Inventory repository; enforces the writable transaction boundary. */
    private final InventoryItemRepository itemRepository;

    /** Registry of the transitions that a challenge causes on an item. */
    private final InventoryItemTransitionService transitions;

    /**
     * {@inheritDoc}
     */
    @Override
    public void deactivateInventoryForAccount(UUID accountId) {
        requireAccountId(accountId);
        for (InventoryItemEntity item : itemRepository.lockByAccountId(accountId)) {
            if (item.getStatus() == ItemStatus.EQUIPPED) {
                item.unequip();
            } else if (item.getStatus() == ItemStatus.RESERVED) {
                // release() clears the attempt, so it is read before.
                String challengeId = item.getReservedChallengeId();
                item.release();
                transitions.recordReleased(item, challengeId);
            }
            item.markInactive();
        }
        log.debug("Deactivated inventory of account {}", accountId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void reactivateInventoryForAccount(UUID accountId) {
        requireAccountId(accountId);
        for (InventoryItemEntity item : itemRepository.lockByAccountId(accountId)) {
            item.markActive();
        }
        log.debug("Reactivated inventory of account {}", accountId);
    }

    private static void requireAccountId(UUID accountId) {
        if (accountId == null) {
            throw new IllegalArgumentException("accountId is required");
        }
    }
}
