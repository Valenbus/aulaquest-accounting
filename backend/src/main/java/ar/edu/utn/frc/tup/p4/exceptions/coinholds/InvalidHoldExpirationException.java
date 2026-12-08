package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import java.time.Instant;

/**
 * A requested expiration cannot be applied to the holds of an order: it is
 * missing, already past, or earlier than a current expiration it would shorten.
 */
public final class InvalidHoldExpirationException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Expiration that was rejected, or null when it was missing. */
    private final Instant expiresAt;

    /**
     * Creates the error for an expiration that cannot be applied.
     * @param rejectedExpiresAt expiration that was rejected, null when missing
     * @param reason why it was rejected, in English
     */
    public InvalidHoldExpirationException(Instant rejectedExpiresAt, String reason) {
        super(reason);
        this.expiresAt = rejectedExpiresAt;
    }

    /** @return expiration that was rejected, or null when it was missing */
    public Instant getExpiresAt() {
        return expiresAt;
    }
}
