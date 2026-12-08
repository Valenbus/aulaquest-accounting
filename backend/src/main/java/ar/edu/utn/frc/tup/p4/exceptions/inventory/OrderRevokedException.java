package ar.edu.utn.frc.tup.p4.exceptions.inventory;

import java.util.Objects;

/**
 * The order of an ITEM_CONFIRMED was revoked by Market before the item arrived, so the item is
 * not credited. The credit transaction rolls back and Market is answered with ITEM_CREDIT_FAILED
 * and the reason ORDER_REVOKED.
 */
@SuppressWarnings("PMD.CommentSize")
public final class OrderRevokedException extends RuntimeException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /** Order of Market that was revoked. */
    private final String orderId;

    /**
     * Builds the exception.
     * @param revokedOrderId order of Market that was revoked
     */
    public OrderRevokedException(String revokedOrderId) {
        super("The order was revoked before the item arrived");
        this.orderId = Objects.requireNonNull(revokedOrderId, "orderId");
    }

    /**
     * Returns the revoked order.
     * @return order of Market
     */
    public String getOrderId() {
        return orderId;
    }
}
