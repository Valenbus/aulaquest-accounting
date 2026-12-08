package ar.edu.utn.frc.tup.p4.entity.coinholds;

/** Why a coin hold was released without being debited. */
public enum HoldReleaseReason {
    /** Another student won the auction. */
    AUCTION_LOST,
    /** Market cancelled the whole auction. */
    AUCTION_CANCELLED,
    /** The bidder withdrew and cannot bid again in that auction. */
    AUCTION_BID_WITHDRAWN,
    /** The direct purchase was not completed. */
    PURCHASE_NOT_COMPLETED,
    /** The collective goal missed its target: the contribution is refunded. */
    COLLECTIVE_GOAL_NOT_REACHED,
    /** Market cancelled the collective goal. */
    COLLECTIVE_CANCELLED,
    /** The contribution arrived after the collective goal had closed. */
    COLLECTIVE_LATE_CONTRIBUTION,
    /** The hold expired before being confirmed. Set only by Accounting. */
    TTL_EXPIRED,
    /** The student's account was deactivated. Set only by Accounting. */
    ACCOUNT_DEACTIVATED,
    /**
     * An AI credits purchase refused for lack of coins: recorded already
     * released, so the lookup by order proves that nothing was retained.
     * Set only by Accounting.
     */
    PURCHASE_REJECTED
}
