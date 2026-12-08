package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Payload of LIQUIDATION_REVERSED: the reversal of a settled attempt was applied.
 *
 * @param correlationId eventId of the CHALLENGE_REVERSED
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param lifeDelta incremental signed life delta applied by the reversal (-1, 0, or 1)
 * @param netLifeDelta cumulative signed net life delta attributable to the attempt after reversal
 * @param lifeReason reversal life outcome reason
 * @param resultRevision last result revision in effect at reversal (0 if never rectified)
 * @param outcomeVersion monotonic version of the attempt's life outcome snapshot
 * @param settlementStatus settlement status (REVERSED)
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationReversedPayload(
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
