package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Signed life delta and outcome reason produced by reversing an attempt's life effect.
 *
 * @param lifeDelta signed incremental life delta written by the reversal (-1, 0, or 1)
 * @param reason specific reversal life outcome reason
 */
@SuppressWarnings("PMD.CommentSize")
public record ReversalLifeOutcome(int lifeDelta, ChallengeLifeOutcomeReason reason) {
}
