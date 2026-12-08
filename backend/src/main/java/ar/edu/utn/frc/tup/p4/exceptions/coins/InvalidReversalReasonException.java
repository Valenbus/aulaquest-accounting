package ar.edu.utn.frc.tup.p4.exceptions.coins;

/** A reversal entry requires a non-empty audit reason. */
public final class InvalidReversalReasonException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an invalid-reason error.
     * @param message reason why the reversal reason was rejected
     */
    public InvalidReversalReasonException(String message) {
        super(message);
    }
}
