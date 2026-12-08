package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * How an attempt was settled, as challenge_settlements registered it.
 * @param challengeType type informed by Motor in the original closure
 * @param verdict verdict of the original closure
 */
public record SettledClosure(ChallengeType challengeType, AttemptStatus verdict) {
}
