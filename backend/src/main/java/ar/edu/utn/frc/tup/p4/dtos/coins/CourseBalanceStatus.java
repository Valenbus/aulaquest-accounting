package ar.edu.utn.frc.tup.p4.dtos.coins;

/** Whether an account of the cohort can receive a grant. */
public enum CourseBalanceStatus {
    /** The student is enrolled: the account can receive a grant. */
    ACTIVE,
    /** The account was closed: a grant to it stays in skipped. */
    INACTIVE
}
