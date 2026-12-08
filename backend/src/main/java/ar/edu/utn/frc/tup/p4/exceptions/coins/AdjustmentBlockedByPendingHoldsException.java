package ar.edu.utn.frc.tup.p4.exceptions.coins;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The adjustment of a rectified attempt would leave totalBalance below
 * reservedBalance, uncovering PENDING coin holds. Rejected before anything is
 * written; the holds are never touched. Same rule as {@link
 * ReversalBlockedByPendingHoldsException}.
 */
public final class AdjustmentBlockedByPendingHoldsException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a blocked-by-pending-holds error.
     * @param accountId account whose reserves would be uncovered
     * @param resultingBalance totalBalance the adjustment would leave
     * @param reservedBalance balance currently held by PENDING holds
     */
    public AdjustmentBlockedByPendingHoldsException(UUID accountId, BigDecimal resultingBalance,
                                                    BigDecimal reservedBalance) {
        super("Adjustment would leave totalBalance " + resultingBalance + " below reservedBalance "
                + reservedBalance + " on account " + accountId);
    }
}
