package ar.edu.utn.frc.tup.p4.exceptions.lives;

import java.util.UUID;

/**
 * Taking a life away in the rectification of an attempt would leave currentLives
 * below reservedLives, uncovering PENDING life holds. Rejected before anything is
 * written. Same rule as {@link LivesReversalBlockedByPendingHoldsException}.
 */
public final class LivesAdjustmentBlockedByPendingHoldsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a blocked-by-pending-holds error.
     * @param account account whose lives would be left uncovered
     * @param livesAfter currentLives the adjustment would leave
     * @param reserved lives reserved by pending holds
     */
    public LivesAdjustmentBlockedByPendingHoldsException(UUID account, int livesAfter, int reserved) {
        super("Adjustment would leave " + livesAfter + " lives in account " + account + " with " + reserved
                + " reserved");
    }
}
