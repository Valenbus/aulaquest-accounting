package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.time.Instant;

/**
 * Economy of one cohort, aggregated only: no student identity.
 * @param courseId requested cohort
 * @param generatedAt when the values were read
 * @param from inclusive window lower bound applied to the ledger values, null when not filtered
 * @param to exclusive window upper bound applied to the ledger values, null when not filtered
 * @param status NO_DATA when the cohort has no account
 * @param accounts total and active accounts
 * @param coins coins totals
 * @param lives lives totals
 * @param items item instances of the active accounts by their state now; the window does not apply
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CourseEconomySummaryResponse(
        @JsonProperty("course_id") String courseId,
        @JsonProperty("generated_at") Instant generatedAt,
        Instant from,
        Instant to,
        EconomyStatus status,
        EconomyAccountsSummary accounts,
        EconomyCoinsSummary coins,
        EconomyLivesSummary lives,
        EconomyItemsSummary items) {
}
