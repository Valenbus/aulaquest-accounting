package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReadOperation;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.BlankIdentifierException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.util.Objects;
import java.util.Set;

/** Resource authorization using only verified identity and confirmed Courses relationships. */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
public final class AccountAuthorizationServiceImpl implements AccountAuthorizationService {
    private static final String STUDENT = PlatformRoles.STUDENT;
    private static final String ADMIN = PlatformRoles.ADMIN;
    private static final String PROFESSOR = PlatformRoles.PROFESSOR;
    private static final String GESTOR = PlatformRoles.GESTOR;
    private static final String MS = PlatformRoles.MS;

    private final CourseAuthorizationPort courses;

    @Override
    public void authorizeAccount(AuthenticatedActor actor, AccountKey key, AccountReadOperation operation) {
        requireActor(actor);
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(operation, "operation");
        switch (operation) {
            case OWN_STATE -> authorizeOwnState(actor, key);
            case STAFF_STATE -> authorizeStaffState(actor, key);
            default -> throw new IllegalArgumentException("Unsupported account read operation");
        }
    }

    @Override
    public void authorizeRanking(AuthenticatedActor actor, String courseCohortId) {
        requireActor(actor);
        if (!hasRole(actor, MS)) {
            throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        requireCoursesAccess(actor, courseCohortId, CourseAccessScope.RANKING_READ);
    }

    @Override
    public void authorizeCohortInOrganization(AuthenticatedActor actor, String courseCohortId) {
        requireActor(actor);
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        requireCoursesAccess(actor, courseCohortId, CourseAccessScope.COHORT_IN_ORGANIZATION);
    }

    @Override
    public void authorizeCohortStaff(AuthenticatedActor actor, String courseCohortId) {
        requireActor(actor);
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        authorizeStaff(actor, courseCohortId);
        // A teaching assignment is looked up inside the organization; an ADMIN has none, so the
        // cohort itself must be confirmed as one of the organization.
        if (hasRole(actor, ADMIN)) {
            requireCoursesAccess(actor, courseCohortId, CourseAccessScope.COHORT_IN_ORGANIZATION);
        }
    }

    @Override
    public void authorizePlatformAdmin(AuthenticatedActor actor) {
        requireActor(actor);
        if (!hasRole(actor, ADMIN)) {
            throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
    }

    @Override
    public ActorRole authorizeCoinGrant(AuthenticatedActor actor, String courseCohortId,
                                        Set<ActorRole> allowedRoles) {
        requireActor(actor);
        if (courseCohortId == null || courseCohortId.isBlank()) {
            throw BlankIdentifierException.forCohort();
        }
        if (allowedRoles.contains(ActorRole.ADMIN) && hasRole(actor, ADMIN)) {
            requireCoursesAccess(actor, courseCohortId, CourseAccessScope.COHORT_IN_ORGANIZATION);
            return ActorRole.ADMIN;
        }
        if (allowedRoles.contains(ActorRole.PROFESSOR) && hasRole(actor, PROFESSOR)) {
            requireCoursesAccess(actor, courseCohortId, CourseAccessScope.TEACHING_WRITE);
            return ActorRole.PROFESSOR;
        }
        throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
    }

    private void authorizeOwnState(AuthenticatedActor actor, AccountKey key) {
        if (!hasRole(actor, STUDENT) || !actor.subjectId().equals(key.studentId())) {
            throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        requireCoursesAccess(actor, key.courseCohortId(), CourseAccessScope.PARTICIPANT_READ);
    }

    private void authorizeStaffState(AuthenticatedActor actor, AccountKey key) {
        authorizeStaff(actor, key.courseCohortId());
    }

    private void authorizeStaff(AuthenticatedActor actor, String cohortId) {
        if (hasRole(actor, ADMIN)) {
            return;
        }
        if (!hasRole(actor, PROFESSOR) && !hasRole(actor, GESTOR)) {
            throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
        requireCoursesAccess(actor, cohortId, CourseAccessScope.TEACHING);
    }

    @SuppressWarnings("PMD.AvoidRethrowingException")
    private void requireCoursesAccess(AuthenticatedActor actor, String cohortId, CourseAccessScope scope) {
        boolean confirmed;
        try {
            confirmed = courses.hasAccess(actor, cohortId, scope);
        } catch (AccountAccessDeniedException exception) {
            throw exception;
        } catch (RuntimeException exception) {
            throw new AccountAccessDeniedException(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE,
                    exception);
        }
        if (!confirmed) {
            throw denied(AccountAccessDeniedException.Reason.FORBIDDEN);
        }
    }

    // The roles arrive already canonical: GatewayIdentityFilter turns ALUMNO and
    // PROFESOR into STUDENT and PROFESSOR (PlatformRoles.canonical).
    private boolean hasRole(AuthenticatedActor actor, String role) {
        return actor.roles().contains(role);
    }

    private void requireActor(AuthenticatedActor actor) {
        if (actor == null) {
            throw denied(AccountAccessDeniedException.Reason.UNAUTHENTICATED);
        }
    }

    private AccountAccessDeniedException denied(AccountAccessDeniedException.Reason reason) {
        return new AccountAccessDeniedException(reason);
    }
}
