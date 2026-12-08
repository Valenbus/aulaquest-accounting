package ar.edu.utn.frc.tup.p4.exceptions.coins;

/** Invalid coins amount: zero, wrong sign, precision loss or out of range. */
public final class InvalidLedgerAmountException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an invalid-amount error.
     * @param message reason why the amount was rejected
     */
    public InvalidLedgerAmountException(String message) {
        super(message);
    }

    /**
     * Creates an invalid-amount error, preserving the underlying cause.
     * @param message reason why the amount was rejected
     * @param cause triggering exception
     */
    public InvalidLedgerAmountException(String message, Throwable cause) {
        super(message, cause);
    }
}
