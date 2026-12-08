package ar.edu.utn.frc.tup.p4.services.lifeholds;

/**
 * Final outcome of the reserved life, already decided by Motor and passed
 * by the challenge liquidation. Accounting never computes it.
 */
public enum LifeResolution {
    /** Passed without risking the life: RELEASED, no ledger entry. */
    CHALLENGE_APPROVED,
    /** Failed but a shield absorbed it: RELEASED, the life is kept, no ledger entry. */
    SHIELD_APPLIED,
    /** Failed: COMMITTED, one life lost and a CHALLENGE_DEDUCT entry. */
    CHALLENGE_FAILED
}
