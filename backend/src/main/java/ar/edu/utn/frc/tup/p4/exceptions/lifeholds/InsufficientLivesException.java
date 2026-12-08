package ar.edu.utn.frc.tup.p4.exceptions.lifeholds;

import java.util.Objects;
import java.util.UUID;

/**
 * The account has no life to reserve: currentLives - reservedLives
 * is below one.
 */
public final class InsufficientLivesException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account without an available life. */
    private final UUID accountId;

    /** Lives that were available when the reservation was attempted. */
    private final int availableLives;

    /**
     * Creates the error for an account without an available life.
     * @param uncoveredAccountId account without an available life
     * @param foundAvailableLives currentLives - reservedLives at that moment
     */
    public InsufficientLivesException(UUID uncoveredAccountId, int foundAvailableLives) {
        super("Insufficient available lives");
        this.accountId = Objects.requireNonNull(uncoveredAccountId, "accountId");
        this.availableLives = foundAvailableLives;
    }

    /** @return account without an available life */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return lives that were available when the reservation was attempted */
    public int getAvailableLives() {
        return availableLives;
    }
}
