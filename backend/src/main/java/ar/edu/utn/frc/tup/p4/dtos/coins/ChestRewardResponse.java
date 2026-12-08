package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * Result of a chest reward. A retry gets the values of the original entry, so
 * a caller that lost the first answer can confirm what was credited.
 * @param status APPLIED now, or ALREADY_APPLIED by an earlier request
 * @param ledgerEntryId entry that holds the credit
 * @param attemptId chest attempt
 * @param studentId student who won
 * @param courseId cohort of the account
 * @param amount amount credited
 * @param balanceAfter total balance right after that entry, not the current one
 * @param creditedAt when the entry was written
 */
@SuppressWarnings("PMD.CommentSize") // one @param per field of the contract
public record ChestRewardResponse(
        Status status,
        @JsonProperty("ledger_entry_id") String ledgerEntryId,
        @JsonProperty("attempt_id") String attemptId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_id") String courseId,
        BigDecimal amount,
        @JsonProperty("balance_after") BigDecimal balanceAfter,
        @JsonProperty("credited_at") Instant creditedAt) {

    /** Whether this request wrote the credit. */
    public enum Status {
        /** This request wrote the credit. */
        APPLIED,
        /** An earlier request wrote it; nothing changed now. */
        ALREADY_APPLIED
    }
}
