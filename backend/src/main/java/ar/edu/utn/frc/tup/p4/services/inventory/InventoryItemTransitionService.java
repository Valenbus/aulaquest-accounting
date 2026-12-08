package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;

import java.util.List;
import java.util.UUID;

/**
 * Records, in the transaction of the change, each transition of an item that
 * a challenge causes, and its purchase and revocation. Call it right after
 * the item changed: it reads the new status and the charges left from the
 * item. It needs an open transaction.
 */
public interface InventoryItemTransitionService {

    /**
     * Records that the item entered the inventory (purchase confirmed by Mercado).
     * @param item item just created, AVAILABLE
     */
    void recordAcquired(InventoryItemEntity item);

    /**
     * Records that Mercado revoked the item (AVAILABLE or EQUIPPED to REVOKED).
     * @param item item already revoked
     * @param before status the item had before the revocation
     */
    void recordRevoked(InventoryItemEntity item, ItemStatus before);

    /**
     * Records that a time based item ended with no challenge (AVAILABLE or EQUIPPED to
     * CONSUMED). It spends no charge.
     * @param item item already expired
     * @param before status the item had before it expired
     */
    void recordExpired(InventoryItemEntity item, ItemStatus before);

    /**
     * Records that a challenge reserved the item (EQUIPPED to RESERVED).
     * @param item item already reserved
     * @param challengeId attempt that reserved it
     */
    void recordReserved(InventoryItemEntity item, String challengeId);

    /**
     * Records that a challenge gave the item back without spending a charge
     * (RESERVED to its previous equipment row, or AVAILABLE when it had none).
     * @param item item already released
     * @param challengeId attempt that had reserved it
     */
    void recordReleased(InventoryItemEntity item, String challengeId);

    /**
     * Records that a challenge closed over the item (RESERVED to its row,
     * AVAILABLE without one, or CONSUMED when its last charge was spent).
     * @param item item already resolved
     * @param challengeId attempt that closed
     * @param chargeSpent whether the resolution spent one charge
     */
    void recordResolved(InventoryItemEntity item, String challengeId, boolean chargeSpent);

    /**
     * Records the RESOLVED row of a late closure (#588).
     * @param item item already resolved
     * @param challengeId attempt settled late
     * @param before status of the item before the resolution
     * @param chargeSpent whether the resolution spent one charge
     */
    void recordLateResolved(InventoryItemEntity item, String challengeId, ItemStatus before, boolean chargeSpent);

    /**
     * Records that the reversal of an attempt gave a spent charge back to the item.
     * @param item item already restored
     * @param challengeId attempt that is reversed
     * @param before status the item had before the charge came back
     */
    void recordRestored(InventoryItemEntity item, String challengeId, ItemStatus before);

    /**
     * Records that a rectification to disapproved spent a charge of a shield that is
     * not reserved (AVAILABLE or EQUIPPED, possibly to CONSUMED).
     * @param item shield already changed
     * @param challengeId attempt that is rectified
     * @param before status the shield had before the charge was spent
     * @param revision revision of the rectification
     */
    void recordRectificationSpent(InventoryItemEntity item, String challengeId, ItemStatus before, int revision);

    /**
     * Records that a rectification to approved gave a spent charge back to the item.
     * @param item item already restored
     * @param challengeId attempt that is rectified
     * @param before status the item had before the charge came back
     * @param revision revision of the rectification
     */
    void recordRectificationRestored(InventoryItemEntity item, String challengeId, ItemStatus before,
                                     int revision);

    /**
     * Reads the transitions that change what an attempt did to its items.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the transitions, oldest first, ties broken by row id
     */
    List<AttemptItemTransition> findAttemptEffectTransitions(UUID accountId, String challengeId);
}
