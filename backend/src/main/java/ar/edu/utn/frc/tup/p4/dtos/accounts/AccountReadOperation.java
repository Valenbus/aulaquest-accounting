package ar.edu.utn.frc.tup.p4.dtos.accounts;

/** Separate policies for reading a student's own account or a staff account. */
public enum AccountReadOperation {
    /** Student's own full state. */
    OWN_STATE,
    /** Full state for an administrator or a teacher linked to the cohort. */
    STAFF_STATE
}
