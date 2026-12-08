package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import java.math.BigDecimal;

/** The requested amount is not valid for the operation. */
public final class InvalidAmountException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Amount that was rejected, or null when it was missing. */
    private final BigDecimal amount;

    /**
     * Creates the error for an invalid amount.
     * @param rejectedAmount amount that was rejected, null when missing
     */
    public InvalidAmountException(BigDecimal rejectedAmount) {
        super("Invalid hold amount");
        this.amount = rejectedAmount;
    }

    /** @return amount that was rejected, or null when it was missing */
    public BigDecimal getAmount() {
        return amount;
    }
}
