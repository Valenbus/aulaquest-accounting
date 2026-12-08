package ar.edu.utn.frc.tup.p4.entity.lifeholds;

/**
 * Why a life hold was released without losing the life.
 * Set only when the hold is RELEASED.
 */
public enum LifeHoldReleaseReason {
    /** Approved without needing protection. Decided by the Challenge Engine. */
    CHALLENGE_APPROVED,
    /** Disapproved, but a shield absorbed the failure and the life was kept. */
    SHIELD_APPLIED,
    /** The student's account was deactivated. Set only by Accounting. */
    ACCOUNT_DEACTIVATED,
    /**
     * The Challenge Engine closed the attempt with CHALLENGE_ABORTED, whatever its
     * closure_reason (CANCELLED, EXPIRED, ABANDONED). Named after that event.
     */
    CHALLENGE_ABORTED,
    /**
     * Released by Accounting's job because the engine confirmed the attempt ended
     * and no closure event reached Accounting. Not a closure of the attempt.
     */
    STALE_RESERVATION
}
