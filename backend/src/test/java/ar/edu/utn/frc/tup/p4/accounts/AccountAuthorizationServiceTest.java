package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountReadOperation;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountAuthorizationServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AccountAuthorizationServiceTest {
    private static final Set<ActorRole> BOTH_GRANT_ROLES = Set.of(ActorRole.PROFESSOR, ActorRole.ADMIN);
    @Mock
    private CourseAuthorizationPort courses;
    private AccountAuthorizationServiceImpl authorization;
    private final AccountKey key = new AccountKey("student-1", "cohort-1");

    @BeforeEach
    void setUp() {
        authorization = new AccountAuthorizationServiceImpl(courses);
    }

    @Test
    void aCoinGrantByAnAssignedProfessorIsConfirmedWithTheWriteScope() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING_WRITE)).thenReturn(true);

        assertEquals(ActorRole.PROFESSOR, authorization.authorizeCoinGrant(professor, "cohort-1", BOTH_GRANT_ROLES));
    }

    @Test
    void aCoinGrantByAProfessorNotAssignedIsForbidden() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING_WRITE)).thenReturn(false);

        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCoinGrant(professor, "cohort-1", BOTH_GRANT_ROLES));
    }

    @Test
    void aCoinGrantByAnAdminNeedsTheCohortInTheOrganization() {
        AuthenticatedActor admin = actor("admin-1", "ADMIN");
        when(courses.hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(true);

        assertEquals(ActorRole.ADMIN, authorization.authorizeCoinGrant(admin, "cohort-1", BOTH_GRANT_ROLES));

        when(courses.hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(false);
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCoinGrant(admin, "cohort-1", BOTH_GRANT_ROLES));
    }

    @Test
    void theConfigurationDecidesWhichRoleCounts() {
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN, () -> authorization.authorizeCoinGrant(
                actor("admin-1", "ADMIN"), "cohort-1", Set.of(ActorRole.PROFESSOR)));
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN, () -> authorization.authorizeCoinGrant(
                actor("prof-1", "PROFESSOR"), "cohort-1", Set.of(ActorRole.ADMIN)));
        verifyNoInteractions(courses);
    }

    @Test
    void aPersonWithBothRolesActsAsProfessorWhenOnlyThatIsAllowed() {
        AuthenticatedActor both = new AuthenticatedActor("both-1", Set.of("ADMIN", "PROFESSOR"));
        when(courses.hasAccess(both, "cohort-1", CourseAccessScope.TEACHING_WRITE)).thenReturn(true);

        assertEquals(ActorRole.PROFESSOR,
                authorization.authorizeCoinGrant(both, "cohort-1", Set.of(ActorRole.PROFESSOR)));
    }

    @Test
    void aGestorOrAStudentNeverMovesCoins() {
        for (String role : Set.of("GESTOR", "STUDENT", "PROFESSOR_READ_ONLY")) {
            assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN, () -> authorization.authorizeCoinGrant(
                    actor("user-1", role), "cohort-1", BOTH_GRANT_ROLES));
        }
        verifyNoInteractions(courses);
    }

    @Test
    void authenticatedStudentWithConfirmedHistoricalParticipationCanReadOwnAccount() {
        AuthenticatedActor student = actor("student-1", "STUDENT");
        when(courses.hasAccess(student, "cohort-1", CourseAccessScope.PARTICIPANT_READ)).thenReturn(true);
        authorization.authorizeAccount(student, key, AccountReadOperation.OWN_STATE);
        verify(courses).hasAccess(student, "cohort-1", CourseAccessScope.PARTICIPANT_READ);
    }

    @Test
    void spanishAliasesAreResolvedByTheGatewayFilterNotHere() {
        // GatewayIdentityFilter turns ALUMNO into STUDENT (GatewayIdentityFilterTest): a raw alias
        // never reaches this service, which reads only the platform names.
        AuthenticatedActor raw = actor("student-1", "ALUMNO");
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(raw, key, AccountReadOperation.OWN_STATE));
        verifyNoInteractions(courses);
    }

    @Test
    void ownStateIsOnlyForStudentsEvenWhenTheIdMatches() {
        AuthenticatedActor professor = actor("student-1", "PROFESSOR");

        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(professor, key, AccountReadOperation.OWN_STATE));
        verifyNoInteractions(courses);
    }

    @Test
    void studentCannotChooseAnotherAccountOrCohortWithoutConfirmedAccess() {
        AuthenticatedActor student = actor("student-2", "STUDENT");
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(student, key, AccountReadOperation.OWN_STATE));
        verifyNoInteractions(courses);

        AuthenticatedActor owner = actor("student-1", "STUDENT");
        when(courses.hasAccess(owner, "cohort-1", CourseAccessScope.PARTICIPANT_READ)).thenReturn(false);
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(owner, key, AccountReadOperation.OWN_STATE));
    }

    @Test
    void administratorCanReadAnotherAccountWithoutTeachingRelationship() {
        authorization.authorizeAccount(actor("admin-1", "ADMIN"), key, AccountReadOperation.STAFF_STATE);
        verifyNoInteractions(courses);
    }

    @Test
    void professorNeedsConfirmedRelationshipWithRequestedCohort() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING)).thenReturn(true);
        authorization.authorizeAccount(professor, key, AccountReadOperation.STAFF_STATE);
        verify(courses).hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING);
    }

    @Test
    void gestorAlsoNeedsConfirmedTeachingRelationship() {
        AuthenticatedActor gestor = actor("gestor-1", "GESTOR");
        when(courses.hasAccess(gestor, "cohort-1", CourseAccessScope.TEACHING)).thenReturn(true);
        authorization.authorizeAccount(gestor, key, AccountReadOperation.STAFF_STATE);
        verify(courses).hasAccess(gestor, "cohort-1", CourseAccessScope.TEACHING);
    }

    @Test
    void professorRoleAloneAndStudentRoleDoNotGrantStaffAccess() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING)).thenReturn(false);
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(professor, key, AccountReadOperation.STAFF_STATE));
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeAccount(actor("student-1", "STUDENT"), key,
                        AccountReadOperation.STAFF_STATE));
    }

    @Test
    void coursesFailureNeverGrantsAccess() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        IllegalStateException failure = new IllegalStateException("Courses timed out");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING)).thenThrow(failure);
        AccountAccessDeniedException denied = assertDenied(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE,
                () -> authorization.authorizeAccount(professor, key, AccountReadOperation.STAFF_STATE));
        assertSame(failure, denied.getCause());
    }

    @Test
    void gatewayFailuresFromTheAuthorizationPortAreReportedAsDependencyUnavailable() {
        AuthenticatedActor professor = actor("prof-1", "PROFESSOR");
        GatewayCallException expired = new GatewayCallException(new GatewayCallException.Details(
                GatewayCallException.Reason.CALLER_UNAUTHENTICATED, "Courses", "GET membership", 401,
                "expired session"), null);
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING)).thenThrow(expired);
        AccountAccessDeniedException denied = assertDenied(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE,
                () -> authorization.authorizeAccount(professor, key, AccountReadOperation.STAFF_STATE));
        assertSame(expired, denied.getCause());
    }

    @Test
    void missingIdentityIsRejectedBeforeConsultingCourses() {
        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED,
                () -> authorization.authorizeAccount(null, key, AccountReadOperation.OWN_STATE));
        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED,
                () -> authorization.authorizeRanking(null, "cohort-1"));
        verifyNoInteractions(courses);
    }

    @Test
    void rankingRequiresTheExternalAuthorizationForItsInternalConsumer() {
        AuthenticatedActor rankingService = actor("ranking-service", "MS");
        when(courses.hasAccess(rankingService, "cohort-1", CourseAccessScope.RANKING_READ)).thenReturn(true);

        authorization.authorizeRanking(rankingService, "cohort-1");

        verify(courses).hasAccess(rankingService, "cohort-1", CourseAccessScope.RANKING_READ);
    }

    @Test
    void rankingDeniesUnconfirmedAccess() {
        AuthenticatedActor actor = actor("ranking-service", "MS");
        when(courses.hasAccess(actor, "cohort-1", CourseAccessScope.RANKING_READ)).thenReturn(false);

        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeRanking(actor, "cohort-1"));
    }

    @Test
    void rankingWithoutCohortIsRejectedBeforeConsultingCourses() {
        AuthenticatedActor rankingService = actor("ranking-service", "MS");

        assertThrows(IllegalArgumentException.class, () -> authorization.authorizeRanking(rankingService, " "));
        assertThrows(IllegalArgumentException.class, () -> authorization.authorizeRanking(rankingService, null));
        verifyNoInteractions(courses);
    }

    @Test
    void rankingRejectsPersonBeforeConsultingCourses() {
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeRanking(actor("viewer-1", "STUDENT"), "cohort-1"));
        verifyNoInteractions(courses);
    }

    @Test
    void cohortInOrganizationAsksCoursesWithTheOrganizationScope() {
        AuthenticatedActor admin = actor("admin-1", "ADMIN");
        when(courses.hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(true);

        authorization.authorizeCohortInOrganization(admin, "cohort-1");

        verify(courses).hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION);
    }

    @Test
    void cohortOutsideTheOrganizationIsForbidden() {
        AuthenticatedActor admin = actor("admin-1", "ADMIN");
        when(courses.hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(false);

        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCohortInOrganization(admin, "cohort-1"));
    }

    @Test
    void cohortInOrganizationRejectsMissingIdentityAndCohortBeforeConsultingCourses() {
        AuthenticatedActor admin = actor("admin-1", "ADMIN");

        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED,
                () -> authorization.authorizeCohortInOrganization(null, "cohort-1"));
        assertThrows(IllegalArgumentException.class, () -> authorization.authorizeCohortInOrganization(admin, " "));
        verifyNoInteractions(courses);
    }

    @Test
    void cohortStaffLetsAnAdministratorInOnlyForACohortOfTheOrganization() {
        AuthenticatedActor admin = actor("admin-1", "ADMIN");
        when(courses.hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(true);
        authorization.authorizeCohortStaff(admin, "cohort-1");
        verify(courses).hasAccess(admin, "cohort-1", CourseAccessScope.COHORT_IN_ORGANIZATION);
        verify(courses, never()).hasAccess(admin, "cohort-1", CourseAccessScope.TEACHING);

        when(courses.hasAccess(admin, "cohort-2", CourseAccessScope.COHORT_IN_ORGANIZATION)).thenReturn(false);
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCohortStaff(admin, "cohort-2"));
    }

    @Test
    void cohortStaffRequiresATeachingAssignmentForProfessorsAndGestors() {
        for (String role : new String[] {"PROFESSOR", "GESTOR"}) {
            AuthenticatedActor staff = actor("staff-" + role, role);
            when(courses.hasAccess(staff, "cohort-1", CourseAccessScope.TEACHING)).thenReturn(true);
            authorization.authorizeCohortStaff(staff, "cohort-1");
            verify(courses).hasAccess(staff, "cohort-1", CourseAccessScope.TEACHING);

            AuthenticatedActor unassigned = actor("other-" + role, role);
            when(courses.hasAccess(unassigned, "cohort-1", CourseAccessScope.TEACHING)).thenReturn(false);
            assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                    () -> authorization.authorizeCohortStaff(unassigned, "cohort-1"));
        }
    }

    @Test
    void cohortStaffRejectsStudentsAndServicesBeforeConsultingCourses() {
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCohortStaff(actor("student-1", "STUDENT"), "cohort-1"));
        assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                () -> authorization.authorizeCohortStaff(actor("ranking-service", "MS"), "cohort-1"));
        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED,
                () -> authorization.authorizeCohortStaff(null, "cohort-1"));
        assertThrows(IllegalArgumentException.class,
                () -> authorization.authorizeCohortStaff(actor("admin-1", "ADMIN"), " "));
        verifyNoInteractions(courses);
    }

    @Test
    void cohortStaffReportsCoursesAsUnavailableWhenItFails() {
        AuthenticatedActor professor = actor("professor-1", "PROFESSOR");
        when(courses.hasAccess(professor, "cohort-1", CourseAccessScope.TEACHING))
                .thenThrow(new IllegalStateException("down"));

        assertDenied(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE,
                () -> authorization.authorizeCohortStaff(professor, "cohort-1"));
    }

    @Test
    void platformTotalsAreForAdministratorsOnlyAndNeverConsultCourses() {
        authorization.authorizePlatformAdmin(actor("admin-1", "ADMIN"));

        for (String role : new String[] {"PROFESSOR", "GESTOR", "STUDENT", "MS"}) {
            assertDenied(AccountAccessDeniedException.Reason.FORBIDDEN,
                    () -> authorization.authorizePlatformAdmin(actor("caller-" + role, role)));
        }
        assertDenied(AccountAccessDeniedException.Reason.UNAUTHENTICATED,
                () -> authorization.authorizePlatformAdmin(null));
        verifyNoInteractions(courses);
    }

    private AuthenticatedActor actor(String id, String role) {
        return new AuthenticatedActor(id, Set.of(role));
    }

    private AccountAccessDeniedException assertDenied(AccountAccessDeniedException.Reason reason, Runnable action) {
        AccountAccessDeniedException denied = assertThrows(AccountAccessDeniedException.class, action::run);
        assertEquals(reason, denied.getReason());
        return denied;
    }
}
