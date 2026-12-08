package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;

/**
 * What the reversal of a settled attempt gave back, for the audit line of
 * the answer to Motor.
 * @param coinsReversed whether the coins credit of the attempt was reversed
 * @param lifeReversed whether the life movement of the attempt was reversed
 * @param chargesRestored how many item charges came back
 * @param lifeOutcome authoritative snapshot of the attempt's life outcome after
 *     the reversal
 */
@SuppressWarnings("PMD.CommentSize")
record ReversalOutcome(
        boolean coinsReversed,
        boolean lifeReversed,
        int chargesRestored,
        ChallengeLifeOutcomeSnapshot lifeOutcome) {

    /**
     * Convenience constructor when no snapshot is attached.
     * @param coins whether the coins credit of the attempt was reversed
     * @param life whether the life movement of the attempt was reversed
     * @param charges how many item charges came back
     */
    ReversalOutcome(boolean coins, boolean life, int charges) {
        this(coins, life, charges, null);
    }
}
