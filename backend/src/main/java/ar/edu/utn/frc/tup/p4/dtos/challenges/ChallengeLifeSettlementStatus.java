package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Authoritative lifecycle status of an attempt's life outcome in Accounting.
 */
public enum ChallengeLifeSettlementStatus {

    /** The attempt has no confirmed settlement in Accounting yet. */
    NOT_SETTLED,

    /** The attempt was settled via CHALLENGE_COMPLETED with a confirmed life outcome. */
    SETTLED,

    /** The attempt's result was rectified via CHALLENGE_RESULT_RECTIFIED. */
    RECTIFIED,

    /** The attempt was closed as aborted via CHALLENGE_ABORTED. */
    ABORTED,

    /** The attempt's settlement was reversed via CHALLENGE_REVERSED. */
    REVERSED,

    /** Historical attempt without verifiable complete evidence of its net life outcome. */
    UNKNOWN
}
