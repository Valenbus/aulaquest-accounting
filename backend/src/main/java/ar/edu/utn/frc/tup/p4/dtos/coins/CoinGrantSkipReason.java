package ar.edu.utn.frc.tup.p4.dtos.coins;

/** Why one student stayed out of an operation that went ahead with the rest. */
public enum CoinGrantSkipReason {
    /** The student has no account in the cohort. */
    ACCOUNT_NOT_FOUND,
    /** The account of the student is no longer active. */
    ACCOUNT_INACTIVE,
    /** A debit would take more than the student has available. */
    INSUFFICIENT_AVAILABLE_BALANCE,
    /** The account is of the actor, who never receives it (#524). */
    SELF_GRANT
}
