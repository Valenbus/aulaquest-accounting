package ar.edu.utn.frc.tup.p4.services.accounts;


/**
 * Tells other domains (coins) whether a cohort was archived, without any flag
 * (#519, ARQ-02).
 */
public interface CohortArchiveLookup {

    /**
     * Whether the cohort was archived.
     * @param courseCohortId external cohort id
     * @return true when it was
     */
    boolean isArchived(String courseCohortId);
}
