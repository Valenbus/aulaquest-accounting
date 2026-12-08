package ar.edu.utn.frc.tup.p4.services.inventory.ports;

import java.util.UUID;

/**
 * Inventory's view of whether the purchase behind an item was paid. Market credits an item
 * before it asks to confirm the coin hold, so an item can exist while its purchase is still
 * pending, or after it was released. Read-only: it never locks or writes a hold.
 */
@SuppressWarnings("PMD.CommentSize")
public interface InventoryPurchasePort {

    /** What is known about the payment of an order. */
    enum PurchaseStatus {
        /** The coin hold of the order is COMMITTED: the coins were debited. */
        CONFIRMED,
        /** The coin hold exists but is PENDING or RELEASED: the item was not paid (yet). */
        NOT_CONFIRMED,
        /** The order has no coin hold in this account. */
        UNKNOWN
    }

    /**
     * Reads the payment status of an order of an account, without locking.
     * @param accountId owner account of the item
     * @param orderId external Market order that credited the item
     * @return the payment status of the order
     */
    PurchaseStatus statusOf(UUID accountId, String orderId);
}
