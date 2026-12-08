package ar.edu.utn.frc.tup.p4.entity.accounts;

/** Account-owned logical deletion reasons. */
public enum AccountDeletionReason {
    /** Reversible enrollment cancellation. */
    STUDENT_UNENROLLED,
    /** Definitive academic cohort archival. */
    COURSE_ARCHIVED
}
