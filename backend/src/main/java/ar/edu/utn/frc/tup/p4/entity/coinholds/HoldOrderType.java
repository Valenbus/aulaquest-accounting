package ar.edu.utn.frc.tup.p4.entity.coinholds;

/** Kind of Market order that a coin hold backs. */
public enum HoldOrderType {
    /** Direct purchase of an item. */
    DIRECT_PURCHASE,
    /** Bid placed in an auction. */
    AUCTION_BID,
    /**
     * Contribution of a student to a collective goal: one hold per
     * contributor, all with the goal's order_id.
     */
    COLLECTIVE_PURCHASE,
    /**
     * Coins a student took into a room of Market's casino (#503).
     * Legacy: casino feature removed; kept to read historical rows.
     * A new hold of this type is rejected.
     */
    CASINO_BUY_IN;

    /**
     * Whether the hold total can be raised with HOLD_INCREASE_REQUESTED. The single
     * rule the service and the entity both apply.
     * @return true for auction bids and collective goal contributions
     */
    public boolean allowsIncrease() {
        return this == AUCTION_BID || this == COLLECTIVE_PURCHASE;
    }

    /**
     * Whether Accounting decides the lifetime and ignores Market's ttl_seconds.
     * @return true for a direct purchase and a legacy casino buy-in
     */
    public boolean accountingDecidesTtl() {
        return this == DIRECT_PURCHASE || this == CASINO_BUY_IN;
    }
}
