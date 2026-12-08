package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The reversal would leave totalBalance below reservedBalance, uncovering
 * PENDING coin holds. Rejected before anything is written; the holds are
 * never touched. Team decision agreed with Persona 4 (PR #14).
 */
public final class ReversalBlockedByPendingHoldsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a blocked-by-pending-holds error.
     * @param accountId account whose reserves would be uncovered
     * @param resultingBalance totalBalance the reversal would leave
     * @param reservedBalance balance currently held by PENDING holds
     */
    public ReversalBlockedByPendingHoldsException(UUID accountId, BigDecimal resultingBalance,
                                                  BigDecimal reservedBalance) {
        super("Reversal would leave totalBalance " + resultingBalance + " below reservedBalance "
                + reservedBalance + " on account " + accountId);
    }
}
