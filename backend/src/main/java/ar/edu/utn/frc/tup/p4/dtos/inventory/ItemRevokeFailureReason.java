package ar.edu.utn.frc.tup.p4.dtos.inventory;

/**
 * Why the item of an order could not be revoked. It travels as the {@code reason} of
 * {@code ITEM_REVOKE_FAILED}. Both mean the student already used the item, so Accounting
 * cannot take it back: Market has to decide what to do with that order.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ItemRevokeFailureReason {
    /** The item spent its last charge in a challenge. */
    ITEM_ALREADY_CONSUMED,
    /** The item is frozen by a challenge attempt that is in progress. */
    ITEM_RESERVED
}
