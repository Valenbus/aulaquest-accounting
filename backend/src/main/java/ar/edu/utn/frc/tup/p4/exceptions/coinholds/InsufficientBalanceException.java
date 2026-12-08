package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import java.math.BigDecimal;
import java.util.Objects;
import java.util.UUID;

/** The account's available balance does not cover the requested amount. */
public final class InsufficientBalanceException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account without enough available balance. */
    private final UUID accountId;

    /** Amount that could not be covered. */
    private final BigDecimal requestedAmount;

    /**
     * Creates the error for an uncovered amount.
     * @param uncoveredAccountId account without enough available balance
     * @param uncoveredAmount amount that could not be covered
     */
    public InsufficientBalanceException(UUID uncoveredAccountId, BigDecimal uncoveredAmount) {
        super("Insufficient available balance");
        this.accountId = Objects.requireNonNull(uncoveredAccountId, "accountId");
        this.requestedAmount = Objects.requireNonNull(uncoveredAmount, "requestedAmount");
    }

    /** @return account without enough available balance */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return amount that could not be covered */
    public BigDecimal getRequestedAmount() {
        return requestedAmount;
    }
}
