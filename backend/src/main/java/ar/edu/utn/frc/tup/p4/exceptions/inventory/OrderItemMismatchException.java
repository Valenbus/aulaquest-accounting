package ar.edu.utn.frc.tup.p4.exceptions.inventory;

import java.util.Objects;

/**
 * An ITEM_CONFIRMED names an order that was already credited with another
 * catalog item. Nothing is credited, the transaction rolls back and Market
 * is answered with ITEM_CREDIT_FAILED and ORDER_ITEM_MISMATCH (#521).
 */
public final class OrderItemMismatchException extends RuntimeException {

    /** Serialization version. */
    private static final long serialVersionUID = 1L;

    /** Order of Market that already has another item. */
    private final String orderId;

    /**
     * Builds the exception.
     * @param creditedOrderId order of Market that already has another item
     */
    public OrderItemMismatchException(String creditedOrderId) {
        super("The order was already credited with another item");
        this.orderId = Objects.requireNonNull(creditedOrderId, "orderId");
    }

    /**
     * Returns the order that already has another item.
     * @return order of Market
     */
    public String getOrderId() {
        return orderId;
    }
}
