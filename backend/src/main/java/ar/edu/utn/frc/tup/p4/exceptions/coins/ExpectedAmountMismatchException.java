package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.math.BigDecimal;

/**
 * The requester's expectedAmount does not match the original entry.
 * expectedAmount is interpreted as a magnitude (always positive) and compared
 * against the absolute value of the original entry's amount; it is never used
 * to compute the compensation itself.
 */
public final class ExpectedAmountMismatchException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an expected-amount-mismatch error.
     * @param expectedAmount magnitude sent by the requester
     * @param actualMagnitude actual magnitude of the original entry
     */
    public ExpectedAmountMismatchException(BigDecimal expectedAmount, BigDecimal actualMagnitude) {
        super("expectedAmount " + expectedAmount + " does not match the original entry magnitude "
                + actualMagnitude);
    }
}
