package ar.edu.utn.frc.tup.p4.entity.coinholds;

import java.math.BigDecimal;
import java.util.Objects;

/**
 * Market order backed by a coin hold, already resolved by Market.
 * @param orderId opaque external order identifier
 * @param orderType kind of order
 * @param amount amount to hold; validated by the entity, may be null
 * @param reference what Market sold with it, opaque (#434); NONE for none
 */
public record HoldOrder(String orderId, HoldOrderType orderType, BigDecimal amount,
                        HoldPurchaseReference reference) {

    /** Rejects a missing order; the amount is left to the entity rules. */
    public HoldOrder {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(orderType, "orderType");
        Objects.requireNonNull(reference, "reference");
    }

    /**
     * An order without purchase data, as every order other than AI credits.
     * @param id opaque external order identifier
     * @param type kind of order
     * @param held amount to hold; validated by the entity, may be null
     */
    public HoldOrder(String id, HoldOrderType type, BigDecimal held) {
        this(id, type, held, HoldPurchaseReference.NONE);
    }
}
