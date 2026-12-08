package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.util.UUID;

/**
 * A reversal was requested against an entry that is itself a COINS_REVERSAL.
 * The plan leaves chained reversals undefined and asks to reject them
 * explicitly instead of allowing unbounded compensation chains.
 */
public final class ReversalOfReversalNotAllowedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a reversal-of-reversal error.
     * @param reversalEntryId the reversal entry that a caller tried to reverse
     */
    public ReversalOfReversalNotAllowedException(UUID reversalEntryId) {
        super("Cannot reverse a reversal entry: " + reversalEntryId);
    }
}
