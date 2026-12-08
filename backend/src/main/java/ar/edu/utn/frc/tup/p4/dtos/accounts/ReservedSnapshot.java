package ar.edu.utn.frc.tup.p4.dtos.accounts;

import java.math.BigDecimal;

/**
 * One account whose reserved counter may not match its PENDING holds, as a
 * single consistent read saw it (#511, OBS-02). Lives are whole numbers.
 * @param accountId id of the account
 * @param organizationId organization of the account, which this global query runs outside of
 * @param studentId student of the account
 * @param courseCohortId cohort of the account
 * @param reserved reserved_balance or reserved_lives
 * @param pendingHolds sum of the PENDING holds of the account, 0 if none
 * @param total total_balance for coins, current_lives for lives
 */
public record ReservedSnapshot(String accountId, String organizationId, String studentId, String courseCohortId,
                               BigDecimal reserved, BigDecimal pendingHolds, BigDecimal total) {

    /**
     * Whether the reserved counter differs from its PENDING holds.
     * @return true if they differ
     */
    public boolean pendingMismatch() {
        return reserved.compareTo(pendingHolds) != 0;
    }

    /**
     * Whether something is reserved above the total (only meaningful for coins).
     * @return true if reserved is positive and above total
     */
    public boolean reservedAboveTotal() {
        return reserved.signum() > 0 && reserved.compareTo(total) > 0;
    }
}
