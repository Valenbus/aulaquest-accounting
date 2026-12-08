package ar.edu.utn.frc.tup.p4.dtos.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Economic outcome of one attempt; numbering in the model, 4.b.b.g.
 *
 * @param studentId student
 * @param courseId cohort
 * @param attemptId attempt
 * @param settlementStatus status
 * @param closureType closure
 * @param reversed reversed
 * @param outcomeVersion life version
 * @param resultRevision revision, 0 at closure
 * @param correlationId last event
 * @param initialCorrelationId closure event
 * @param attemptEffect effect
 * @param accountNow account
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeEconomicOutcomeResponse(
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_id") String courseId,
        @JsonProperty("attempt_id") String attemptId,
        @JsonProperty("settlement_status") ChallengeLifeSettlementStatus settlementStatus,
        @JsonProperty("closure_type") ChallengeClosureType closureType,
        boolean reversed,
        @JsonProperty("outcome_version") Integer outcomeVersion,
        @JsonProperty("result_revision") Integer resultRevision,
        @JsonProperty("correlation_id") String correlationId,
        @JsonProperty("initial_correlation_id") String initialCorrelationId,
        @JsonProperty("attempt_effect") AttemptEffect attemptEffect,
        @JsonProperty("account_now") AccountNow accountNow) {

    /**
     * Copy with the maximum of lives, read apart from the transaction.
     * @param maximum PAR-12 maximum, or null
     * @return the new response
     */
    public ChallengeEconomicOutcomeResponse withMaxLives(Integer maximum) {
        return new ChallengeEconomicOutcomeResponse(studentId, courseId, attemptId, settlementStatus,
                closureType, reversed, outcomeVersion, resultRevision, correlationId, initialCorrelationId,
                attemptEffect, accountNow.withMaxLives(maximum));
    }
}
