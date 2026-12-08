package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics.Result;

/**
 * Outcome of settling a completed challenge attempt, including its metric result,
 * signed effective life delta, and reliable life outcome reason.
 *
 * @param result metric outcome of the settlement
 * @param lifeDelta signed effective life delta (-1, 0, or 1)
 * @param lifeReason reliable cause of the life outcome
 */
record SettledAttemptOutcome(Result result, int lifeDelta, ChallengeLifeOutcomeReason lifeReason) {
}
