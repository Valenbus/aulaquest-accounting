package ar.edu.utn.frc.tup.p4.dtos.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * Internal HTTP response with the authoritative life outcome of a challenge attempt.
 *
 * @param studentId external student identifier
 * @param courseId external course/cohort identifier
 * @param attemptId challenge attempt identifier (id_attempt of Motor)
 * @param settlementStatus current settlement status of the attempt
 * @param closureType original closure type (COMPLETED or ABORTED), or null when not settled
 * @param reversed whether the attempt was reversed
 * @param outcomeVersion monotonic version of the life outcome snapshot, or null when not settled/unknown
 * @param resultRevision result revision; 0 is the initial closure, see numbering in the model; null if not settled
 * @param correlationId event_id that established the current version, or null when not settled
 * @param initialCorrelationId event_id of the original closure, or null when not settled
 * @param initialLifeDelta signed initial life delta (-1, 0, 1), or null when not settled/unknown
 * @param initialLifeReason initial life outcome reason, or null when not settled/unknown
 * @param lastLifeDelta signed incremental life delta of the latest operation, or null when not settled/unknown
 * @param netLifeDelta signed cumulative net life delta attributable to the attempt, or null when not settled/unknown
 * @param lifeReason current effective life outcome reason, or null when not settled/unknown
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeLifeOutcomeResponse(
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
        @JsonProperty("initial_life_delta") Integer initialLifeDelta,
        @JsonProperty("initial_life_reason") ChallengeLifeOutcomeReason initialLifeReason,
        @JsonProperty("last_life_delta") Integer lastLifeDelta,
        @JsonProperty("net_life_delta") Integer netLifeDelta,
        @JsonProperty("life_reason") ChallengeLifeOutcomeReason lifeReason) {

    /**
     * Maps a domain snapshot into the wire response for a student, course, and attempt.
     * @param studentId student identifier
     * @param courseId course identifier
     * @param attemptId attempt identifier
     * @param snapshot domain snapshot
     * @return HTTP response record
     */
    public static ChallengeLifeOutcomeResponse from(
            String studentId,
            String courseId,
            String attemptId,
            ChallengeLifeOutcomeSnapshot snapshot) {
        return new ChallengeLifeOutcomeResponse(
                studentId,
                courseId,
                attemptId,
                snapshot.settlementStatus(),
                snapshot.closureType(),
                snapshot.reversed(),
                snapshot.outcomeVersion(),
                snapshot.resultRevision(),
                snapshot.correlationId(),
                snapshot.initialCorrelationId(),
                snapshot.initialLifeDelta(),
                snapshot.initialLifeReason(),
                snapshot.lastLifeDelta(),
                snapshot.netLifeDelta(),
                snapshot.lifeReason());
    }
}
