package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * eventType values of the purchase refund exchange on accounting.events (#435). They travel as
 * a String in the JSON: use {@link #name()} when building a message.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum PurchaseRefundEventType {
    /** Market asks to refund a purchase it confirmed and could not deliver (inbound command). */
    PURCHASE_REFUND_REQUESTED,
    /** The purchase was refunded (reply, correlationId = the eventId of the request). */
    PURCHASE_REFUNDED,
    /** The refund was refused; nothing changed except the saved rejection (reply). */
    PURCHASE_REFUND_REJECTED
}
