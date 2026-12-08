package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * Proposed rejection reasons for {@code COIN_LEDGER_REVERSAL_REJECTED}, matching
 * the response contract sketched for BackOffice through Persona 8. Not a closed
 * contract: BackOffice and Persona 8 still have to confirm the topic and shape.
 * Each reason has a fixed message, the only text published with it: no ids, no
 * amounts and nothing echoed from the request. The detail stays in the exception.
 */
public enum CoinLedgerReversalRejectionReason {
    /** The original ledger entry does not exist. */
    LEDGER_ENTRY_NOT_FOUND("The ledger entry does not exist."),
    /** The original entry already has a compensating reversal. */
    ALREADY_REVERSED("The ledger entry was already reversed."),
    /** The original entry is itself a COINS_REVERSAL. */
    REVERSAL_OF_REVERSAL_NOT_ALLOWED("A reversal entry cannot be reversed."),
    /** The reason/description was blank or longer than the stored length. */
    INVALID_REASON("The reversal needs a non-blank description of at most 100 characters."),
    /** expectedAmount did not match the original entry's magnitude. */
    EXPECTED_AMOUNT_MISMATCH("The expected amount does not match the amount of the ledger entry."),
    /** The requesting actor is not ADMIN, or the role could not be parsed. */
    NOT_AUTHORIZED("Only an ADMIN can request a coins reversal."),
    /** The owning account is inactive. */
    ACCOUNT_STATE_NOT_ALLOWED("The account of the ledger entry is not active."),
    /** The reversal would leave totalBalance below reservedBalance. */
    REVERSAL_BLOCKED_BY_PENDING_HOLDS(
            "The reversal would leave the balance below the amount reserved by pending holds.");

    /** Fixed text published with this reason. */
    private final String message;

    CoinLedgerReversalRejectionReason(String fixedMessage) {
        this.message = fixedMessage;
    }

    /**
     * Fixed text published with this reason.
     * @return a short human-readable message with no ids or amounts
     */
    public String getMessage() {
        return message;
    }
}
