package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

/**
 * An auction bid or collective goal arrived without a usable ttlSeconds:
 * missing, not positive or over the cap.
 */
public final class InvalidHoldTtlException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Value that was rejected, or null when it was missing. */
    private final Long ttlSeconds;

    /**
     * Creates the error for a missing, non-positive or out-of-range lifetime.
     * @param rejectedTtlSeconds value that was rejected, null when missing
     */
    public InvalidHoldTtlException(Long rejectedTtlSeconds) {
        this(rejectedTtlSeconds, null);
    }

    /**
     * Creates the error for a lifetime whose expiration instant cannot be represented.
     * @param rejectedTtlSeconds value that was rejected
     * @param cause arithmetic failure computing the expiration, null when none
     */
    public InvalidHoldTtlException(Long rejectedTtlSeconds, Throwable cause) {
        super("The hold needs a positive ttlSeconds within the configured cap", cause);
        this.ttlSeconds = rejectedTtlSeconds;
    }

    /** @return value that was rejected, or null when it was missing */
    public Long getTtlSeconds() {
        return ttlSeconds;
    }
}
