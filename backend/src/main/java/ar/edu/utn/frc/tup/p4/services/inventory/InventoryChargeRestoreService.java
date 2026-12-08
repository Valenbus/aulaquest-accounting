package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import java.util.List;
import java.util.UUID;

/**
 * Gives back the charges that a settled attempt spent on items, when the attempt is reversed
 * (CHALLENGE_REVERSED). It joins the transaction of the caller (MANDATORY) and never opens its
 * own. It publishes no event: the item and its charges are Accounting's own, and the front shows
 * them. A REVOKED item never gets a charge back.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface InventoryChargeRestoreService {

    /**
     * Items whose charge the closure of the attempt spent, whatever its rectifications did
     * afterwards. It is what Motor listed when it closed the attempt.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items; empty if the closure spent no charge
     */
    List<UUID> findClosureSpentChargeItemIds(UUID accountId, String challengeId);

    /**
     * Items whose charge the attempt spent, net of its rectifications, as the registry of
     * transitions says.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return ids of the items; empty if the attempt has no charge spent
     */
    List<UUID> findSpentChargeItemIds(UUID accountId, String challengeId);

    /**
     * Tells whether the attempt already got a charge back.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if some item already has its CHARGE_RESTORED for the attempt
     */
    boolean anyChargeRestored(UUID accountId, String challengeId);

    /**
     * Gives back one charge to each item the attempt spent, except the REVOKED ones.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param actorId who asked for the reversal, for the audit line
     * @param actorRole role with which they asked
     * @return how many items got their charge back
     */
    int restoreChargesForChallenge(UUID accountId, String challengeId, UUID actorId, ActorRole actorRole);
}
