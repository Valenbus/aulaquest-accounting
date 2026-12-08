package ar.edu.utn.frc.tup.p4.services.accounts.ports;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;

/** Authorizes account reads through Courses and verified local archive history. */
public interface CourseAuthorizationPort {

    /**
     * Queries the verified cohort relationship without account writes or locks.
     * False means access is denied by Courses or by local input validation, never a timeout or
     * unavailable dependency.
     * PARTICIPANT_READ supports archived cohorts through the account created by their past enrollment.
     * @param actor verified actor, including their own subject identifier
     * @param courseCohortId cohort being accessed
     * @param scope relationship/access being checked
     * @return true if access is confirmed, false if it is denied or the cohort identifier is invalid
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException with DEPENDENCY_UNAVAILABLE on failure
     */
    boolean hasAccess(AuthenticatedActor actor, String courseCohortId, CourseAccessScope scope);
}
