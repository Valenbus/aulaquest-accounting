package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Items of a closure of Motor that arrived after the stale reservation job released
 * the reservation of the attempt (#588). The job put every item back in its row, so
 * none is RESERVED for the attempt any more: these methods work over the items the
 * attempt reserved and released, read from the registry of transitions, and spend
 * charges with the rule of the rectification (AVAILABLE, EQUIPPED or RESERVED by
 * another attempt, with charges left). Every method runs in the liquidation
 * transaction of the caller, with the account already locked.
 */
@SuppressWarnings("PMD.CommentSize") // the rules of a late closure, and one @param per argument
public interface InventoryLateClosureService {

    /**
     * Shields (effect ABSORB_FAILURE) that Motor listed and the attempt had reserved.
     * @param accountId account of the attempt
     * @param challengeId attempt settled late (the id_attempt of Motor)
     * @param listed item ids Motor listed in active_item
     * @return the ids, in a fixed order
     */
    List<UUID> findReleasedShields(UUID accountId, String challengeId, List<UUID> listed);

    /**
     * Items that are not shields, that Motor listed and the attempt had reserved, whose
     * consumption rule is CONSUME_ON_PASS_ONLY.
     * @param accountId account of the attempt
     * @param challengeId attempt settled late (the id_attempt of Motor)
     * @param listed item ids Motor listed in active_item
     * @return the ids, in a fixed order
     */
    List<UUID> findReleasedPassOnlyItems(UUID accountId, String challengeId, List<UUID> listed);

    /**
     * Resolves every item the attempt reserved and released, like the closure would
     * have: one RESOLVED transition each. An item in {@code spend} spends one charge if
     * it still can; the last one consumes it and publishes ITEM_CONSUMED. One that
     * cannot (no charges, REVOKED or CONSUMED) keeps its state and is audited. The
     * others, and the time based ones, are recorded without spending anything.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt settled late (the id_attempt of Motor)
     * @param spend ids whose charge the closure spends, already filtered by the rules
     * @param eventId CHALLENGE_COMPLETED of Motor, for the audit lines
     * @param producer producer of that event, the actor of the audit lines
     * @return the ids that did spend a charge
     */
    Set<UUID> resolveReleasedItems(UUID accountId, String challengeId, List<UUID> spend, String eventId,
                                   String producer);
}
