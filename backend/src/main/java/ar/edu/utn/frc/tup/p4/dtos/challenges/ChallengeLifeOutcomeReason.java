package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Reliable cause of the effective life outcome attributable to a challenge attempt.
 */
@SuppressWarnings("PMD.CommentSize")
public enum ChallengeLifeOutcomeReason {

    /** The attempt had no life at stake (lifeAtStake = false or LLM challenge). */
    NO_LIFE_AT_STAKE,

    /** The attempt was approved without changing lives. */
    APPROVED_NO_LIFE_CHANGE,

    /** The attempt was disapproved, but a shield absorbed the failure and kept the life. */
    SHIELD_APPLIED,

    /** The attempt was disapproved with a life at stake and no shield, deducting a life. */
    LIFE_DEDUCTED,

    /** A recovery challenge (LIVES) was approved and credited one life. */
    LIFE_RECOVERED,

    /** A recovery challenge (LIVES) was approved while the account was already at maximum lives. */
    RECOVERY_AT_MAXIMUM,

    /** A recovery challenge (LIVES) was disapproved, crediting no life. */
    RECOVERY_FAILED,

    /** The attempt was closed as aborted (CHALLENGE_ABORTED), moving no lives. */
    CHALLENGE_ABORTED,

    /** The attempt's life movement was reversed in full. */
    REVERSED,

    /** The attempt's lost life reversal was capped because the account was already at maximum lives. */
    REVERSED_AT_MAXIMUM,

    /** The attempt's loss had been truncated at zero lives, so its reversal moved zero lives. */
    REVERSED_AT_FLOOR,

    /** The attempt was reversed without any life movement to undo. */
    REVERSED_NO_LIFE_CHANGE
}
