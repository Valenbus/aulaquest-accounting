package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.util.UUID;

/** The ledger entry that a reversal request points to does not exist. */
public final class LedgerEntryNotFoundException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a missing-entry error.
     * @param ledgerEntryId identifier that could not be found
     */
    public LedgerEntryNotFoundException(UUID ledgerEntryId) {
        super("Ledger entry not found: " + ledgerEntryId);
    }
}
