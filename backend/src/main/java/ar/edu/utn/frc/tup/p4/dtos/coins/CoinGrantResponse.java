package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Result of one operation; a retry with the same grant id answers the same body.
 * @param grantId id of the operation
 * @param courseId cohort of the operation
 * @param operation CREDIT or DEBIT
 * @param amount amount per student, always positive
 * @param target how the recipients were chosen
 * @param appliedCount students who received the movement
 * @param totalAmount amount times the students who received it, always positive
 * @param applied one entry per student who received the movement
 * @param skippedCount students who stayed out
 * @param skipped one entry per student who stayed out
 * @param createdDatetime when the operation ran
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinGrantResponse(
        @JsonProperty("grant_id") UUID grantId,
        @JsonProperty("course_id") String courseId,
        CoinGrantOperation operation,
        BigDecimal amount,
        CoinGrantTarget target,
        @JsonProperty("applied_count") int appliedCount,
        @JsonProperty("total_amount") BigDecimal totalAmount,
        List<CoinGrantAppliedEntry> applied,
        @JsonProperty("skipped_count") int skippedCount,
        List<CoinGrantSkippedEntry> skipped,
        @JsonProperty("created_datetime") Instant createdDatetime) {
}
