package ar.edu.utn.frc.tup.p4.exceptions.accounts;

/** A cohort still has accounts requiring archival; its durable job remains pending. */
public final class CohortArchiveIncompleteException extends RuntimeException {
    private static final long serialVersionUID = 1L;

    public CohortArchiveIncompleteException(String cohortId) {
        super("Cohort archive remains pending: " + cohortId);
    }
}
