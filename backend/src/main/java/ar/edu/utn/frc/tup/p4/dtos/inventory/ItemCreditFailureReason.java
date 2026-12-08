package ar.edu.utn.frc.tup.p4.dtos.inventory;

/**
 * Why an {@code ITEM_CONFIRMED} could not be credited. It travels as the
 * {@code reason} of {@code ITEM_CREDIT_FAILED}, the event Market already listens to.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ItemCreditFailureReason {
    /** The student has no account in that course cohort. */
    ACCOUNT_NOT_FOUND,
    /** The account exists but it was deactivated. */
    ACCOUNT_INACTIVE,
    /** The payload carries a value the inventory cannot store: empty, too long or without charges. */
    INVALID_ITEM,
    /** No longer sent (tpi-accounting#447): a time based item is credited. The value is kept for Market. */
    UNSUPPORTED_ITEM_MODE,
    /** Market revoked the order before the item arrived, so the item is not credited. */
    ORDER_REVOKED,
    /** The order was already credited with another catalog item (#521, INV-02). */
    ORDER_ITEM_MISMATCH,
    /** The retries ran out on a technical failure: nothing was credited, Market can send it again. */
    TECHNICAL_FAILURE
}
