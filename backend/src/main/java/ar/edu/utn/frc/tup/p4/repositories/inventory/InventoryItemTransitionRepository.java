package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.AttemptItemTransition;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import java.util.List;
import java.util.UUID;

/**
 * Registry of the transitions of an inventory item: those a challenge causes,
 * plus its purchase and revocation. It
 * needs an open transaction and joins it: the row commits or rolls back with
 * the transition it records.
 */
public interface InventoryItemTransitionRepository {

    /**
     * Inserts the row unless the item already has one for the attempt and the
     * kind of transition. Never throws on a duplicate and never changes the
     * existing row.
     * @param transition transient row built by its factory
     * @return 1 if it inserted, 0 if the transition was already recorded
     */
    int registerIfAbsent(InventoryItemTransitionEntity transition);

    /**
     * Items whose charge the attempt spent in the account, net of the rectifications
     * (RESOLVED and RECTIFICATION_SPENT with a charge spent, minus
     * RECTIFICATION_RESTORED).
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items, without repeats
     */
    List<UUID> findSpentItemIds(UUID accountId, String challengeId);

    /**
     * Items whose charge the closure of the attempt spent (RESOLVED with a charge
     * spent), whatever the rectifications did afterwards.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items, without repeats
     */
    List<UUID> findClosureSpentItemIds(UUID accountId, String challengeId);

    /**
     * Items that already got their charge back for the attempt (CHARGE_RESTORED).
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items, without repeats
     */
    List<UUID> findRestoredItemIds(UUID accountId, String challengeId);

    /**
     * Shields resolved by the settlement of the attempt.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items, without repeats
     */
    List<UUID> findResolvedShieldItemIds(UUID accountId, String challengeId);

    /**
     * Items the attempt reserved and a release put back in their row, with no
     * resolution of the attempt yet: what a late closure resolves after the stale
     * reservation job (#588).
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items, without repeats, in a fixed order
     */
    List<UUID> findReleasedUnresolvedItemIds(UUID accountId, String challengeId);

    /**
     * Transitions that change what an attempt did to its items (RESOLVED,
     * CHARGE_RESTORED, RECTIFICATION_SPENT, RECTIFICATION_RESTORED), with the
     * item copy taken at purchase.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the transitions, oldest first, ties broken by row id
     */
    List<AttemptItemTransition> findAttemptEffectTransitions(UUID accountId, String challengeId);
}
