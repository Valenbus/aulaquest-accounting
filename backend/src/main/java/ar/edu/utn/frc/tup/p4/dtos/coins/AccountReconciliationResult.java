package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Cached balance versus ledger sum; diagnostic only, never corrects.
 * @param accountId account that was verified
 * @param studentId external student of the account
 * @param courseCohortId external cohort of the account
 * @param observedBalance totalBalance read from the account
 * @param reconstructedBalance sum of every signed ledger amount
 * @param difference observed minus reconstructed; zero means consistent
 * @param checkedAt instant when the comparison was taken
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle requires one @param per component
public record AccountReconciliationResult(
        @JsonProperty("account_id") UUID accountId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_cohort_id") String courseCohortId,
        @JsonProperty("observed_balance") BigDecimal observedBalance,
        @JsonProperty("reconstructed_balance") BigDecimal reconstructedBalance,
        BigDecimal difference,
        @JsonProperty("checked_at") Instant checkedAt) {

    /** @return true when observed and reconstructed balances match exactly */
    public boolean isConsistent() {
        return difference.signum() == 0;
    }
}
