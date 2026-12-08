package ar.edu.utn.frc.tup.p4.dtos.inventory;

/**
 * Accounting event types emitted by the inventory module, resolved from the
 * operation that produces each event. The event type fixes the outbox routing.
 */
@SuppressWarnings("PMD.CommentSize")
public enum InventoryEventType {
    /** A purchased item instance was credited to a student account. */
    ITEM_CREDITED,
    /** Result of an equip request from Roadmap. */
    ITEM_EQUIP_RESULT,
    /** Result of an unequip request from Roadmap. */
    ITEM_UNEQUIP_RESULT,
    /** A reserved item spent its last charge while a challenge was liquidated. */
    ITEM_CONSUMED,
    /** An ITEM_CONFIRMED from Market could not be credited; Market cancels the order. */
    ITEM_CREDIT_FAILED,
    /** Answer to an ITEM_REVOKE_REQUESTED: the item was taken back, or there was none to take back. */
    ITEM_REVOKED,
    /** Answer to an ITEM_REVOKE_REQUESTED: the item is in use and cannot be taken back. */
    ITEM_REVOKE_FAILED
}
