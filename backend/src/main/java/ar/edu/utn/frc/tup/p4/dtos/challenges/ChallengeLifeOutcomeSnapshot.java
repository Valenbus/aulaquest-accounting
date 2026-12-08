package ar.edu.utn.frc.tup.p4.dtos.challenges;

import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;

/**
 * Authoritative versioned snapshot of an attempt's life outcome.
 *
 * @param settlementStatus current settlement status of the attempt
 * @param closureType original closure type (COMPLETED or ABORTED), or null when not settled/unknown
 * @param reversed whether the attempt was reversed
 * @param outcomeVersion monotonic version of the life outcome snapshot, or null when not settled/unknown
 * @param resultRevision current result revision (0 at initial settlement, >= 1 when rectified, null when not settled)
 * @param correlationId event_id that established the current version, or null when not settled
 * @param initialCorrelationId event_id of the original closure, or null when not settled
 * @param initialLifeDelta signed initial life delta (-1, 0, 1), or null when not settled/unknown
 * @param initialLifeReason initial life outcome reason, or null when not settled/unknown
 * @param lastLifeDelta signed incremental life delta of the latest operation, or null when not settled/unknown
 * @param netLifeDelta signed cumulative net life delta attributable to the attempt, or null when not settled/unknown
 * @param lifeReason current effective life outcome reason, or null when not settled/unknown
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeLifeOutcomeSnapshot(
        ChallengeLifeSettlementStatus settlementStatus,
        ChallengeClosureType closureType,
        boolean reversed,
        Integer outcomeVersion,
        Integer resultRevision,
        String correlationId,
        String initialCorrelationId,
        Integer initialLifeDelta,
        ChallengeLifeOutcomeReason initialLifeReason,
        Integer lastLifeDelta,
        Integer netLifeDelta,
        ChallengeLifeOutcomeReason lifeReason) {

    /**
     * Builds a snapshot for an attempt that has not been settled yet.
     * @return not-settled snapshot with null deltas
     */
    public static ChallengeLifeOutcomeSnapshot notSettled() {
        return new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.NOT_SETTLED,
                null,
                false,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null);
    }

    /**
     * Builds a snapshot for a historical attempt whose complete life outcome sequence cannot be verified.
     * @param closureType closure type if known
     * @param reversed whether a reversal trace exists
     * @param resultRevision latest revision if known
     * @param correlationId latest correlation id if known
     * @param initialCorrelationId initial settlement correlation id if known
     * @return unknown snapshot with null net_life_delta
     */
    public static ChallengeLifeOutcomeSnapshot unknown(
            ChallengeClosureType closureType,
            boolean reversed,
            Integer resultRevision,
            String correlationId,
            String initialCorrelationId) {
        return new ChallengeLifeOutcomeSnapshot(
                ChallengeLifeSettlementStatus.UNKNOWN,
                closureType,
                reversed,
                null,
                resultRevision,
                correlationId,
                initialCorrelationId,
                null,
                null,
                null,
                null,
                null);
    }
}
