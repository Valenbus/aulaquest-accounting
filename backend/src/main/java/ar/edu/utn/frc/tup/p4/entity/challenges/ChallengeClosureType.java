package ar.edu.utn.frc.tup.p4.entity.challenges;

/**
 * How Motor closed an attempt that Accounting processed: the first closure
 * of the attempt decides the reason that rejects any later one.
 */
public enum ChallengeClosureType {
    /** CHALLENGE_COMPLETED: the attempt was settled. */
    COMPLETED,
    /** CHALLENGE_ABORTED: the attempt was aborted and its reservations released. */
    ABORTED
}
