package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Payload of LIQUIDATION_APPLIED: Motor's closure was not rejected.
 *
 * @param correlationId eventId of the Motor closure
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param lifeDelta signed effective initial life delta (-1, 0, or 1)
 * @param netLifeDelta signed cumulative net life delta attributable to the attempt
 * @param lifeReason reliable reason of the life outcome
 * @param resultRevision initial result revision (0)
 * @param outcomeVersion monotonic version of the attempt's life outcome snapshot (1)
 * @param settlementStatus settlement status (SETTLED or ABORTED)
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationAppliedPayload(
        String correlationId,
        String studentId,
        String courseId,
        String attemptId,
        Integer lifeDelta,
        Integer netLifeDelta,
        ChallengeLifeOutcomeReason lifeReason,
        Integer resultRevision,
        Integer outcomeVersion,
        ChallengeLifeSettlementStatus settlementStatus) {

}
