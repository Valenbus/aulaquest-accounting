package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.math.BigDecimal;

/**
 * Payload of LIQUIDATION_ADJUSTED: the rectification of an attempt was applied, also when no coin
 * moved.
 *
 * @param correlationId eventId of the CHALLENGE_RESULT_RECTIFIED
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param attemptId id_attempt of Motor
 * @param resultRevision revision that was applied
 * @param coinsDelta coins written to the ledger, with sign; zero if nothing moved
 * @param coinsTotal coins credited to the attempt after the adjustment
 * @param lifeDelta effective incremental change of currentLives, with sign; zero if no life moved
 * @param netLifeDelta cumulative signed net life delta attributable to the attempt after this revision
 * @param lifeReason resulting life outcome reason after this revision
 * @param outcomeVersion monotonic version of the attempt's life outcome snapshot
 * @param settlementStatus settlement status (RECTIFIED)
 */
@SuppressWarnings("PMD.CommentSize")
public record LiquidationAdjustedPayload(
        String correlationId,
        String studentId,
        String courseId,
        String attemptId,
        int resultRevision,
        BigDecimal coinsDelta,
        BigDecimal coinsTotal,
        int lifeDelta,
        Integer netLifeDelta,
        ChallengeLifeOutcomeReason lifeReason,
        Integer outcomeVersion,
        ChallengeLifeSettlementStatus settlementStatus) {

}
