package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReadOperation;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;

import java.util.Set;

/** Person 1 resource policies, evaluated before reading account data; no write transaction or lock. */
public interface AccountAuthorizationService {

    /**
     * Checks identity, operation and cohort; archived cohorts retain authorized historical reads.
     * OWN_STATE requires the student's own identity. STAFF_STATE requires ADMIN or a linked PROFESSOR.
     * @param actor identity from the verified provider
     * @param key target student and cohort
     * @param operation resource policy to apply
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    void authorizeAccount(AuthenticatedActor actor, AccountKey key, AccountReadOperation operation);

    /**
     * Checks confirmed ranking-read access for the authenticated internal consumer.
     * @param actor identity from the verified provider
     * @param courseCohortId requested cohort
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    void authorizeRanking(AuthenticatedActor actor, String courseCohortId);

    /**
     * Confirms through Courses that the cohort belongs to the organization of the caller, so a
     * report of a foreign cohort is refused instead of answered with an empty body.
     * @param actor identity from the verified provider
     * @param courseCohortId requested cohort
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException FORBIDDEN if the
     *         cohort is not found in the caller organization, DEPENDENCY_UNAVAILABLE if Courses fails
     */
    void authorizeCohortInOrganization(AuthenticatedActor actor, String courseCohortId);

    /**
     * Checks staff access to the aggregates of a whole cohort, with the same rule as STAFF_STATE:
     * ADMIN, or a PROFESSOR or GESTOR that Courses confirms as teaching in the cohort. An ADMIN is
     * also confirmed through Courses: the cohort must belong to the caller organization.
     * @param actor identity from the verified provider
     * @param courseCohortId requested cohort
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    void authorizeCohortStaff(AuthenticatedActor actor, String courseCohortId);

    /**
     * Checks access to the aggregates of every cohort of the caller organization: ADMIN only. A
     * PROFESSOR or GESTOR is assigned to cohorts, and an organization total has no cohort Courses
     * could confirm. The totals themselves are filtered by the organization of the request.
     * @param actor identity from the verified provider
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if the actor is not ADMIN
     */
    void authorizePlatformAdmin(AuthenticatedActor actor);

    /**
     * Checks who may move coins by hand in a cohort. An ADMIN must be in the organization of the
     * cohort; a PROFESSOR must be assigned to it, and a GESTOR or a read-only professor never
     * passes. Each role only counts when the configuration allows it. Calls Courses: never inside
     * a transaction.
     * @param actor identity from the verified provider
     * @param courseCohortId requested cohort
     * @param allowedRoles roles the configuration allows
     * @return the role the actor acts with; ADMIN when the actor has both
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if access is not verified
     */
    ActorRole authorizeCoinGrant(AuthenticatedActor actor, String courseCohortId, Set<ActorRole> allowedRoles);
}
