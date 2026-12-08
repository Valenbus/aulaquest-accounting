package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * Reasons published in PURCHASE_REFUND_REJECTED (#435). Every one but TECHNICAL_FAILURE is final:
 * the same command gets the same answer, so Market reviews the order instead of retrying.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum PurchaseRefundRejectionReason {
    /** No hold with that id in the organization. */
    HOLD_NOT_FOUND,
    /** The hold is not COMMITTED: nothing was charged, or it was released. */
    HOLD_NOT_COMMITTED,
    /** Not a refundable purchase: another order type, no offer_id, or a losing bid. */
    HOLD_NOT_REFUNDABLE,
    /** The hold belongs to another order or another account than the one named. */
    ORDER_HOLD_MISMATCH,
    /** amount differs from the debit that the confirmation left. */
    AMOUNT_MISMATCH,
    /** amount is missing, not a number or not positive. */
    INVALID_AMOUNT,
    /** reason is missing, blank or longer than the ledger column (100 characters). */
    INVALID_REASON,
    /** llm_order_status is not text or is longer than 64 characters. */
    INVALID_LLM_ORDER_STATUS,
    /** No account for that student and course in the organization. */
    ACCOUNT_NOT_FOUND,
    /** The account is inactive (provisional rule, to confirm with the PO). */
    ACCOUNT_INACTIVE,
    /**
     * The refund ran out of retries on a technical failure and nothing was refunded. Not final:
     * Market may ask again with another event_id.
     */
    TECHNICAL_FAILURE
}
