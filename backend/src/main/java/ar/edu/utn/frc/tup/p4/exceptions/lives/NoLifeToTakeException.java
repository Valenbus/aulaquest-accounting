package ar.edu.utn.frc.tup.p4.exceptions.lives;

import java.util.UUID;

/**
 * Taking a life away in the rectification of a recovery attempt, but the account
 * has none: currentLives is already zero, so no pending hold is involved. Rejected
 * before anything is written.
 */
public final class NoLifeToTakeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a no-life-to-take error.
     * @param account account without lives to take
     */
    public NoLifeToTakeException(UUID account) {
        super("Account " + account + " has no life to take");
    }
}
