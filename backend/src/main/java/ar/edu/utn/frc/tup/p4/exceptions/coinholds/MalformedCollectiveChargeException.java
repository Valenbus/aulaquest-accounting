package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

/**
 * A registrable collective charge carries malformed data.
 *
 * <p>Answered COLLECTIVE_PURCHASE_REJECTED/MALFORMED_COMMAND, never retried.
 * It names no hold: the rejection is about the goal, not a contribution.</p>
 */
public final class MalformedCollectiveChargeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the format error.
     * @param message detail published in COLLECTIVE_PURCHASE_REJECTED
     * @param cause parse failure, null when none
     */
    public MalformedCollectiveChargeException(String message, Throwable cause) {
        super(message, cause);
    }
}
