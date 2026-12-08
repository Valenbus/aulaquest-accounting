package ar.edu.utn.frc.tup.p4.dtos.coinholds;

/**
 * Reason code of a rejected Market command, shared by two reply events: HOLD_REJECTED, for
 * the five commands of a hold (the four of a single hold plus the expiry extension of an
 * order), and COLLECTIVE_PURCHASE_REJECTED, for the batch charge of a collective goal.
 * HOLD_SET_MISMATCH, BATCH_TOO_LARGE and TECHNICAL_FAILURE only ever travel in the second one.
 * HOLD_NOT_FOUND, ACCOUNT_NOT_FOUND, HOLD_ALREADY_EXISTS, INVALID_HOLD_STATE and
 * INSUFFICIENT_BALANCE are in the published contract with Market; INVALID_AMOUNT is the
 * InvalidAmountException rule of the model. Market confirmed the ten reasons of HOLD_REJECTED,
 * ACCOUNT_INACTIVE, INVALID_ORDER_TYPE, INVALID_TTL and MALFORMED_COMMAND among them, in
 * tpi-market#200 (2026-10-18). HOLD_SET_MISMATCH, BATCH_TOO_LARGE and TECHNICAL_FAILURE are still
 * pending their confirmation.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum HoldRejectionReason {
    /** No account exists for the student and course of the command. */
    ACCOUNT_NOT_FOUND,
    /** The account exists but is inactive. */
    ACCOUNT_INACTIVE,
    /** The order already has a hold, in any status: an order owns one hold forever. */
    HOLD_ALREADY_EXISTS,
    /** The holdId of the command does not match any hold. */
    HOLD_NOT_FOUND,
    /** The hold is no longer PENDING. */
    INVALID_HOLD_STATE,
    /** The available balance does not cover the amount, the delta or the confirmed debit. */
    INSUFFICIENT_BALANCE,
    /** Amount not positive, or a bid not above the current one (InvalidAmountException in the model). */
    INVALID_AMOUNT,
    /**
     * Increase on a hold that is not an auction bid nor a collective goal contribution, or
     * a single confirm of a collective goal contribution.
     */
    INVALID_ORDER_TYPE,
    /**
     * An auction or collective create without a positive ttlSeconds within the cap of its type (a
     * direct purchase ignores it), or an expiry extension that is past, beyond the cap or would
     * shorten a hold of the order.
     */
    INVALID_TTL,
    /**
     * The holds of a collective charge do not match what Market listed: a hold is missing, one is
     * not PENDING, one belongs to another order, or the stored amounts do not add up to the
     * expected total. Nothing is charged. Name proposed by Market; pending their confirmation.
     */
    HOLD_SET_MISMATCH,
    /**
     * A collective charge lists more holds than app.holds.collective.max-batch-size allows. Pending
     * confirmation with Market.
     */
    BATCH_TOO_LARGE,
    /**
     * A collective charge ran out of retries for a technical reason. Nothing is charged and Market
     * may ask again with another event_id. Pending confirmation with Market.
     */
    TECHNICAL_FAILURE,
    /** Missing field, id without UUID format or reason not accepted. */
    MALFORMED_COMMAND
}
