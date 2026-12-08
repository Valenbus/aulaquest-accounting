package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.UUID;

/**
 * Moves the charge of the shield of an attempt whose verdict changed. The shield is
 * the item with effect ABSORB_FAILURE that the attempt reserved (at most one). It
 * joins the transaction of the caller, publishes no event and tells Motor nothing.
 * Every movement carries the revision that caused it.
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface InventoryShieldAdjustmentService {

    /**
     * Tells whether a shield of the attempt has a spent charge today: the closure
     * spent it, or a rectification did, and nothing gave it back. It is the starting
     * state of the first rectification of an attempt.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if the shield of the attempt is spent
     */
    boolean isShieldSpent(UUID accountId, String challengeId);

    /**
     * Spends one charge of the shield of the attempt, if it can be spent: it is
     * AVAILABLE or EQUIPPED, not revoked, and has charges left (provisional rule). The
     * shield is locked first.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param revision revision of the rectification
     * @return -1 if a charge was spent, 0 if there is no shield to spend
     */
    int spendShieldCharge(UUID accountId, String challengeId, int revision);

    /**
     * Gives back one charge to the shield of the attempt that is spent. A CONSUMED
     * item goes back to AVAILABLE. A REVOKED item never gets a charge back.
     * @param accountId account of the attempt, already locked
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @param revision revision of the rectification
     * @return +1 if a charge came back, 0 if there was nothing to give back
     */
    int restoreShieldCharge(UUID accountId, String challengeId, int revision);
}
