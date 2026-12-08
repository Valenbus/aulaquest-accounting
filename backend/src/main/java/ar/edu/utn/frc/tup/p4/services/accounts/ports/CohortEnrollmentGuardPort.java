package ar.edu.utn.frc.tup.p4.services.accounts.ports;

/** Person-1 C3 supplies a durable guard against enrollment during or after archival. */
public interface CohortEnrollmentGuardPort {
    /** Joins the transaction and holds the cohort control lock through its commit. */
    void requireOpen(String courseCohortId);
}
