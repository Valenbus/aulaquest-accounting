package ar.edu.utn.frc.tup.p4.exceptions.lives;

import java.util.UUID;

/**
 * Taking a life back would leave currentLives below reservedLives (or below
 * zero), so a pending life hold would no longer be covered. The reversal is
 * refused and nothing is written. It is translated to
 * REVERSAL_BLOCKED_BY_PENDING_HOLDS, as the coins reversal is.
 */
public final class LivesReversalBlockedByPendingHoldsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the error.
     * @param account account whose lives would be left uncovered
     * @param livesAfter currentLives the reversal would leave
     * @param reserved lives reserved by pending holds
     */
    public LivesReversalBlockedByPendingHoldsException(UUID account, int livesAfter, int reserved) {
        super("Reversal would leave " + livesAfter + " lives in account " + account + " with " + reserved
                + " reserved");
    }
}
