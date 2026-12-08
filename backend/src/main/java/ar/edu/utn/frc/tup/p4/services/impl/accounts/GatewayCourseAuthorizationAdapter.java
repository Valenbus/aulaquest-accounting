package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseMembershipResponse;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.entity.accounts.StudentAccountEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseAuthorizationMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseAuthorizationMetrics.Result;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayFailures;
import io.micrometer.core.instrument.Timer;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

/** Confirms current cohort access through Courses and the platform Gateway. */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
// Every Courses lookup of an account read, with its failures, is its purpose.
@SuppressWarnings("PMD.GodClass")
public class GatewayCourseAuthorizationAdapter implements CourseAuthorizationPort {
    private static final String MEMBERSHIP_PATH =
            "/api/course/course-cohorts/{id}/membership?user_id={userId}&organization_id={organizationId}";
    private static final String COHORT_PATH =
            "/api/course/course-cohorts/{id}?organization_id={organizationId}";
    // Roles of a membership as Courses answers them: Courses' contract, not the platform roles
    // of the actor (PlatformRoles), even where both are written the same.
    private static final String MEMBERSHIP_STUDENT = "STUDENT";
    private static final String ACTIVE = "ACTIVE";
    private static final String MEMBERSHIP_PROFESSOR = "PROFESSOR";
    // Cursos answers a missing or inactive cohort with its generic 404 type (ErrorTypes.typeFor):
    // it has no cohort-specific one. The Gateway's own route-not-found keeps failing closed (503).
    private static final String MISSING_COHORT_TYPE = "resource-not-found";
    private static final Set<String> TEACHING_ROLES = Set.of("GESTOR", MEMBERSHIP_PROFESSOR, "PROFESSOR_READ_ONLY");

    private final GatewayClient gateway;
    private final StudentAccountRepository accounts;
    private final CourseAuthorizationMetrics metrics;

    @Override
    public boolean hasAccess(AuthenticatedActor actor, String courseCohortId, CourseAccessScope scope) {
        String cohortId = canonicalCohortId(courseCohortId);
        if (cohortId == null) {
            metrics.decision(scope, Result.DENIED);
            return false;
        }
        try {
            boolean granted = switch (scope) {
                case PARTICIPANT_READ -> hasMembership(actor, cohortId, MEMBERSHIP_STUDENT, scope);
                case TEACHING -> hasMembership(actor, cohortId, null, scope);
                case TEACHING_WRITE -> isAssignedProfessor(actor, cohortId);
                case RANKING_READ -> isActiveCohort(cohortId);
                case COHORT_IN_ORGANIZATION -> isCohortInOrganization(cohortId);
            };
            metrics.decision(scope, granted ? Result.GRANTED : Result.DENIED);
            return granted;
        } catch (AccountAccessDeniedException exception) {
            metrics.decision(scope, Result.UNAVAILABLE);
            throw exception;
        }
    }

    private boolean hasMembership(AuthenticatedActor actor, String cohortId, String requiredRole,
                                  CourseAccessScope scope) {
        if (actor == null || actor.subjectId() == null || actor.subjectId().isBlank()) {
            return false;
        }
        CourseMembershipResponse membership;
        try {
            membership = coursesGet(MEMBERSHIP_PATH, CourseMembershipResponse.class, scope,
                    cohortId, actor.subjectId(), organization());
        } catch (GatewayCallException exception) {
            if (isMissingCohort(exception)) {
                return MEMBERSHIP_STUDENT.equals(requiredRole) && isArchivedParticipant(actor, cohortId);
            }
            throw dependencyFailure(exception);
        }
        requireMembershipOf(membership, cohortId);
        if (!Boolean.TRUE.equals(membership.canRead())) {
            return MEMBERSHIP_STUDENT.equals(requiredRole) && isArchivedParticipant(actor, cohortId);
        }
        if (membership.role() == null) {
            throw dependencyFailure();
        }
        if (requiredRole != null) {
            return requiredRole.equals(membership.role())
                    || isEnrolledTeacher(actor, cohortId, membership.role());
        }
        return TEACHING_ROLES.contains(membership.role());
    }

    // Only the exact role: a person who is also enrolled keeps it, and the historical access of
    // an archived participant does not apply to a write.
    private boolean isAssignedProfessor(AuthenticatedActor actor, String cohortId) {
        if (actor == null) {
            return false;
        }
        CourseMembershipResponse membership;
        try {
            membership = coursesGet(MEMBERSHIP_PATH, CourseMembershipResponse.class,
                    CourseAccessScope.TEACHING_WRITE, cohortId, actor.subjectId(), organization());
        } catch (GatewayCallException exception) {
            if (isMissingCohort(exception)) {
                return false;
            }
            throw dependencyFailure(exception);
        }
        requireMembershipOf(membership, cohortId);
        return Boolean.TRUE.equals(membership.canRead()) && MEMBERSHIP_PROFESSOR.equals(membership.role());
    }

    private void requireMembershipOf(CourseMembershipResponse membership, String cohortId) {
        if (membership == null || membership.courseCohortId() == null || membership.canRead() == null
                || !cohortId.equals(canonicalCohortId(membership.courseCohortId()))) {
            throw dependencyFailure();
        }
    }

    // Courses answers one role per cohort and a teaching assignment wins over a validated
    // enrollment, so a person who is both never reads STUDENT. Their active account proves the
    // enrollment: it opens and closes only with the events of Courses (#384).
    private boolean isEnrolledTeacher(AuthenticatedActor actor, String cohortId, String role) {
        return TEACHING_ROLES.contains(role)
                && actor.roles().contains(PlatformRoles.STUDENT)
                && accounts.findByKey(new AccountKey(actor.subjectId(), cohortId))
                        .filter(StudentAccountEntity::isActive)
                        .isPresent();
    }

    private boolean isArchivedParticipant(AuthenticatedActor actor, String cohortId) {
        if (actor == null || !actor.roles().contains(PlatformRoles.STUDENT)) {
            return false;
        }
        return accounts.findByKey(new AccountKey(actor.subjectId(), cohortId))
                .filter(account -> !account.isActive())
                .filter(account -> account.getDeletionReason() == AccountDeletionReason.COURSE_ARCHIVED)
                .filter(account -> accounts.wasActiveWhenArchived(account.getId()))
                .isPresent();
    }

    private boolean isActiveCohort(String cohortId) {
        try {
            CourseCohortResponse response = coursesGet(COHORT_PATH, CourseCohortResponse.class,
                    CourseAccessScope.RANKING_READ, cohortId, organization());
            if (response == null || response.id() == null
                    || !cohortId.equals(canonicalCohortId(response.id()))) {
                throw dependencyFailure();
            }
            return ACTIVE.equals(response.status()) && Boolean.TRUE.equals(response.isActive());
        } catch (GatewayCallException exception) {
            if (isMissingCohort(exception)) {
                return false;
            }
            throw dependencyFailure(exception);
        }
    }

    // Courses scopes the cohort lookup by organization and answers 404 for a foreign cohort, so a
    // found cohort proves it belongs to the caller organization. Status is irrelevant: reports of
    // archived cohorts stay readable.
    private boolean isCohortInOrganization(String cohortId) {
        try {
            CourseCohortResponse response = coursesGet(COHORT_PATH, CourseCohortResponse.class,
                    CourseAccessScope.COHORT_IN_ORGANIZATION, cohortId, organization());
            if (response == null || response.id() == null
                    || !cohortId.equals(canonicalCohortId(response.id()))) {
                throw dependencyFailure();
            }
            return true;
        } catch (GatewayCallException exception) {
            if (isMissingCohort(exception)) {
                return false;
            }
            throw dependencyFailure(exception);
        }
    }

    private <T> T coursesGet(String path, Class<T> responseType, CourseAccessScope scope,
                             Object... pathVariables) {
        Timer.Sample sample = metrics.startCoursesCall();
        try {
            return gateway.get(ServiceTarget.COURSES, path, responseType, pathVariables);
        } finally {
            metrics.stopCoursesCall(sample, scope);
        }
    }

    // Courses requires a service principal to assert the organization in the query (decision P9),
    // exactly as Accounting requires it from its own callers. A person reaches this adapter with
    // the organization the Gateway injected; without one the blank value keeps the call fail-closed.
    private static String organization() {
        return OrganizationContext.current().orElse("");
    }

    private boolean isMissingCohort(GatewayCallException exception) {
        if (exception.getReason() != GatewayCallException.Reason.NOT_FOUND
                || !(exception.getCause() instanceof RestClientResponseException response)) {
            return false;
        }
        return MISSING_COHORT_TYPE.equals(GatewayFailures.problemType(response));
    }

    private AccountAccessDeniedException dependencyFailure(GatewayCallException exception) {
        return new AccountAccessDeniedException(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE,
                exception);
    }

    private AccountAccessDeniedException dependencyFailure() {
        return new AccountAccessDeniedException(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE);
    }

    private String canonicalCohortId(String cohortId) {
        try {
            return UUID.fromString(cohortId).toString();
        } catch (IllegalArgumentException | NullPointerException exception) {
            return null;
        }
    }
}
