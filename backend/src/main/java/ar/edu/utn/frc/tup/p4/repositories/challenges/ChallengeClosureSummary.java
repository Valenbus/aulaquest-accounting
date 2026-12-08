package ar.edu.utn.frc.tup.p4.repositories.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;

/**
 * How the first closure of an attempt ended, read from challenge_settlements.
 * @param closureType COMPLETED or ABORTED
 * @param challengeType type of the challenge, null for an abort
 * @param verdict verdict of the attempt, null for an abort
 */
public record ChallengeClosureSummary(ChallengeClosureType closureType, ChallengeType challengeType,
                                      AttemptStatus verdict) {
}
