package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import java.util.Objects;
import java.util.UUID;

/**
 * A hold already exists for the same account and order.
 * An order owns a single hold forever, in any status.
 */
public final class HoldAlreadyExistsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Account that already has the hold. */
    private final UUID accountId;

    /** Market order that already has the hold. */
    private final String orderId;

    /**
     * Creates the error for a duplicated hold, in any status.
     * @param existingAccountId account that already has the hold
     * @param existingOrderId Market order that already has the hold
     */
    public HoldAlreadyExistsException(UUID existingAccountId, String existingOrderId) {
        super("A hold already exists for this account and order");
        this.accountId = Objects.requireNonNull(existingAccountId, "accountId");
        this.orderId = Objects.requireNonNull(existingOrderId, "orderId");
    }

    /** @return account that already has the hold */
    public UUID getAccountId() {
        return accountId;
    }

    /** @return Market order that already has the hold */
    public String getOrderId() {
        return orderId;
    }
}
