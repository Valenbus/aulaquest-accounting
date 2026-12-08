package ar.edu.utn.frc.tup.p4.services.accounts;

/** Resumable person-1 archive worker; no whole-cohort transaction. */
public interface AccountArchiveWorker {
    void runCohort(String courseCohortId);
}
