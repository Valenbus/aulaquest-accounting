package ar.edu.utn.frc.tup.p4.dtos.coinholds;

/**
 * eventType values of the coin hold events that Accounting publishes on accounting.events.
 * Most answer a Market command; HOLD_RELEASED also leaves on an account deactivation and
 * HOLD_EXPIRED only from the expiration job, both without a command behind them.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum CoinHoldEventType {
    /** The hold was created as PENDING. */
    HOLD_CREATED,
    /** The auction bid total was raised. */
    HOLD_INCREASED,
    /** The hold was debited and is COMMITTED. */
    HOLD_CONFIRMED,
    /** The hold was released and is RELEASED, by a command or by an account deactivation. */
    HOLD_RELEASED,
    /** The expiration of the PENDING holds of an order was moved later. */
    HOLDS_EXPIRY_EXTENDED,
    /** The command failed; the hold, if any, did not change. */
    HOLD_REJECTED,
    /** The expiration job released the hold because its TTL passed. */
    HOLD_EXPIRED,
    /**
     * Every contribution of a collective goal was debited in one batch. Covers several students,
     * so its partition key is courseId:orderId and not studentId:courseId.
     */
    COLLECTIVE_PURCHASE_CONFIRMED,
    /**
     * The batch charge of a collective goal was rejected and nothing was debited. Separate from
     * HOLD_REJECTED because it is about a goal and not about one hold: it carries no holdId and
     * shares the partition key of the confirmation.
     */
    COLLECTIVE_PURCHASE_REJECTED
}
