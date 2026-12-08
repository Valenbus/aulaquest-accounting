package ar.edu.utn.frc.tup.p4.dtos.accounts;

/** Local proposal for Courses authorization queries, not a published wire enum. */
public enum CourseAccessScope {
    /** Valid teaching relationship in the requested cohort. */
    TEACHING,
    /** A professor assigned to the cohort, never a GESTOR nor a read-only professor. */
    TEACHING_WRITE,
    /** Participant access, including historical access to an archived cohort. */
    PARTICIPANT_READ,
    /** Internal consumer authorized to obtain the minimal ranking input for one cohort. */
    RANKING_READ,
    /** The cohort exists inside the caller organization, whatever its status. */
    COHORT_IN_ORGANIZATION
}
