package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.util.UUID;

/**
 * The original entry already has a compensating reversal.
 * Raised only by the locking pre-check. A violation of the database unique
 * constraint on {@code reversion_of_id} is never translated into this
 * business rejection: it leaves the transaction rollback-only, so it
 * propagates as an unexpected failure instead.
 */
public final class DuplicateReversalException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a duplicate-reversal error.
     * @param originalEntryId original entry that was already reversed
     */
    public DuplicateReversalException(UUID originalEntryId) {
        super("Ledger entry already reversed: " + originalEntryId);
    }
}
