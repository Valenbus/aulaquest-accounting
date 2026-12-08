package ar.edu.utn.frc.tup.p4.accounts;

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
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseAuthorizationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.GatewayCourseAuthorizationAdapter;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.web.client.RestClientResponseException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(TestOrganizationExtension.class)
class GatewayCourseAuthorizationAdapterTest {
    private static final String COHORT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String OTHER = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    private static final String STUDENT_ID = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    private static final String MEMBERSHIP =
            "/api/course/course-cohorts/{id}/membership?user_id={userId}&organization_id={organizationId}";
    private static final String COHORT_PATH =
            "/api/course/course-cohorts/{id}?organization_id={organizationId}";
    /** What Cursos (develop 8f5cf5fc) answers for a missing or inactive cohort: its generic 404 type. */
    private static final String COURSES_MISSING_COHORT = "{\"type\":\"https://tpi.utn.frc/errors/resource-not-found\","
            + "\"title\":\"Not Found\",\"status\":404,\"detail\":\"Cohort not found\"}";
    /** The Gateway's own 404 when it has no route to Cursos. */
    private static final String GATEWAY_NO_ROUTE = "{\"type\":\"https://tpi.utn.frc/errors/route-not-found\","
            + "\"title\":\"Not Found\",\"status\":404}";
    private final GatewayClient gateway = mock(GatewayClient.class);
    private final StudentAccountRepository accounts = mock(StudentAccountRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CourseAuthorizationMetrics metrics = new CourseAuthorizationMetrics(registry);
    private final GatewayCourseAuthorizationAdapter adapter = new GatewayCourseAuthorizationAdapter(gateway, accounts,
            metrics);
    private final AuthenticatedActor student = new AuthenticatedActor(STUDENT_ID, Set.of("STUDENT"));

    @Test
    void readsCoursesSnakeCaseMembership() throws Exception {
        String json = "{\"course_cohort_id\":\"" + COHORT + "\",\"role\":\"STUDENT\","
                + "\"can_read\":true,\"can_write\":false}";
        CourseMembershipResponse response = new ObjectMapper().readValue(json, CourseMembershipResponse.class);
        assertEquals(COHORT, response.courseCohortId());
        assertTrue(response.canRead());
        assertTrue(adapterHasMembership(response, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void alsoReadsCamelCaseMembershipDuringContractTransitions() throws Exception {
        String json = "{\"courseCohortId\":\"" + COHORT + "\",\"role\":\"STUDENT\",\"canRead\":true}";
        CourseMembershipResponse response = new ObjectMapper().readValue(json, CourseMembershipResponse.class);
        assertEquals(COHORT, response.courseCohortId());
        assertTrue(response.canRead());
    }

    @Test
    void participantMustBeAReadableStudentInTheRequestedCohort() {
        assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, "PROFESSOR", true),
                CourseAccessScope.PARTICIPANT_READ));
        assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, "STUDENT", false),
                CourseAccessScope.PARTICIPANT_READ));
        assertUnavailable(() -> adapterHasMembership(new CourseMembershipResponse(OTHER, "STUDENT", true),
                CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void writingCoinsNeedsExactlyAReadableProfessorOfTheCohort() {
        assertTrue(adapterHasMembership(new CourseMembershipResponse(COHORT, "PROFESSOR", true),
                CourseAccessScope.TEACHING_WRITE));
        assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, "PROFESSOR", false),
                CourseAccessScope.TEACHING_WRITE));
        for (String role : Set.of("GESTOR", "PROFESSOR_READ_ONLY", "STUDENT")) {
            assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, role, true),
                    CourseAccessScope.TEACHING_WRITE));
        }
        assertUnavailable(() -> adapterHasMembership(new CourseMembershipResponse(OTHER, "PROFESSOR", true),
                CourseAccessScope.TEACHING_WRITE));
    }

    /** #384: Courses answers the teaching role to a person who is also a validated student of the cohort. */
    @Test
    void aStudentAssignedAsTeacherInTheCohortReadsTheirOwnActiveAccount() {
        when(accounts.findByKey(new AccountKey(STUDENT_ID, COHORT))).thenReturn(Optional.of(
                StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                        new AccountKey(STUDENT_ID, COHORT), OTHER, STUDENT_ID)));

        for (String role : Set.of("GESTOR", "PROFESSOR", "PROFESSOR_READ_ONLY")) {
            assertTrue(adapterHasMembership(new CourseMembershipResponse(COHORT, role, true),
                    CourseAccessScope.PARTICIPANT_READ));
        }
    }

    @Test
    void aTeacherWithAnInactiveAccountIsNotAParticipant() {
        StudentAccountEntity unenrolled = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                new AccountKey(STUDENT_ID, COHORT), OTHER, STUDENT_ID);
        unenrolled.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.parse("2026-10-01T00:00:00Z"));
        when(accounts.findByKey(new AccountKey(STUDENT_ID, COHORT))).thenReturn(Optional.of(unenrolled));

        assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, "PROFESSOR", true),
                CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void aTeacherWithoutThePlatformStudentRoleNeverLooksForAnAccount() {
        AuthenticatedActor professor = new AuthenticatedActor(STUDENT_ID, Set.of("PROFESSOR"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, professor.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, "PROFESSOR", true));

        assertFalse(adapter.hasAccess(professor, COHORT, CourseAccessScope.PARTICIPANT_READ));
        verifyNoInteractions(accounts);
    }

    @Test
    void teachingAcceptsEveryReadableTeachingAssignment() {
        for (String role : Set.of("GESTOR", "PROFESSOR", "PROFESSOR_READ_ONLY")) {
            assertTrue(adapterHasMembership(new CourseMembershipResponse(COHORT, role, true),
                    CourseAccessScope.TEACHING));
        }
        assertFalse(adapterHasMembership(new CourseMembershipResponse(COHORT, "STUDENT", true),
                CourseAccessScope.TEACHING));
    }

    @Test
    void explicitMembershipDenialIsNotAnAvailabilityFailure() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));
        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertEquals(1.0, authorizationCount("participant_read", "denied"));
    }

    @Test
    void archivedAccountProvesPastStudentParticipationAfterCoursesDeniesCurrentMembership() {
        StudentAccountEntity archived = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey(student.subjectId(), COHORT),
                OTHER, student.subjectId());
        archived.deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.parse("2026-10-01T00:00:00Z"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT))).thenReturn(Optional.of(archived));
        when(accounts.wasActiveWhenArchived(archived.getId())).thenReturn(true);

        assertTrue(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void archivedStudentAccountNeverGrantsTeachingAccess() {
        AuthenticatedActor teacherAndFormerStudent = new AuthenticatedActor(STUDENT_ID,
                Set.of("PROFESSOR", "STUDENT"));
        StudentAccountEntity archived = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                new AccountKey(teacherAndFormerStudent.subjectId(), COHORT), OTHER,
                teacherAndFormerStudent.subjectId());
        archived.deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.parse("2026-10-01T00:00:00Z"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, teacherAndFormerStudent.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));

        assertFalse(adapter.hasAccess(teacherAndFormerStudent, COHORT, CourseAccessScope.TEACHING));
        verifyNoInteractions(accounts);
    }

    @Test
    void activeAccountDoesNotProveArchivedParticipation() {
        StudentAccountEntity active = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey(student.subjectId(), COHORT),
                OTHER, student.subjectId());
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT))).thenReturn(Optional.of(active));
        when(accounts.wasActiveWhenArchived(active.getId())).thenReturn(true);

        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void missingCohortCanUseArchivedParticipationButMissingGatewayRouteCannot() {
        StudentAccountEntity archived = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey(student.subjectId(), COHORT),
                OTHER, student.subjectId());
        archived.deactivate(AccountDeletionReason.COURSE_ARCHIVED, Instant.parse("2026-10-01T00:00:00Z"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(COURSES_MISSING_COHORT))
                .thenThrow(notFound(GATEWAY_NO_ROUTE))
                .thenThrow(notFound("{}"))
                .thenThrow(notFound("{\"type\":\"cohort-not-found\"}"));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT))).thenReturn(Optional.of(archived));
        when(accounts.wasActiveWhenArchived(archived.getId())).thenReturn(true);

        assertTrue(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        // A type Cursos does not use is not read as a missing cohort: it fails closed.
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void missingCohortWithoutArchivedAccountIsADenialNotAnAvailabilityFailure() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(COURSES_MISSING_COHORT));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT))).thenReturn(Optional.empty());

        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertEquals(1.0, authorizationCount("participant_read", "denied"));
        assertNull(registry.find(CourseAuthorizationMetrics.AUTHORIZATION)
                .tag("permission", "participant_read").tag("result", "unavailable").counter());
    }

    @Test
    void accountUnenrolledBeforeArchiveDoesNotRegainHistoricalAccess() {
        StudentAccountEntity formerlyUnenrolled = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID,
                new AccountKey(student.subjectId(), COHORT), OTHER, student.subjectId());
        formerlyUnenrolled.deactivate(AccountDeletionReason.STUDENT_UNENROLLED,
                Instant.parse("2026-09-20T00:00:00Z"));
        formerlyUnenrolled.deactivate(AccountDeletionReason.COURSE_ARCHIVED,
                Instant.parse("2026-10-01T00:00:00Z"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT)))
                .thenReturn(Optional.of(formerlyUnenrolled));
        when(accounts.wasActiveWhenArchived(formerlyUnenrolled.getId())).thenReturn(false);

        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void unenrolledAccountDoesNotProveArchivedParticipation() {
        StudentAccountEntity unenrolled = StudentAccountEntity.create(TestOrganizations.TEST_ORGANIZATION_ID, new AccountKey(student.subjectId(), COHORT),
                OTHER, student.subjectId());
        unenrolled.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.parse("2026-10-01T00:00:00Z"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));
        when(accounts.findByKey(new AccountKey(student.subjectId(), COHORT))).thenReturn(Optional.of(unenrolled));
        when(accounts.wasActiveWhenArchived(unenrolled.getId())).thenReturn(true);

        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
    }

    @Test
    void unavailableCoursesAndIncompleteResponsesFailClosed() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(failure(GatewayCallException.Reason.UNAVAILABLE))
                .thenReturn(new CourseMembershipResponse(COHORT, null, true));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertEquals(2.0, authorizationCount("participant_read", "unavailable"));
        assertEquals(2L, registry.get(CourseAuthorizationMetrics.COURSES_CALL)
                .tag("permission", "participant_read").timer().count());
    }

    @Test
    void membershipUsesTheActorExplicitlyWithTheServiceToken() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, "STUDENT", true));
        assertTrue(adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertEquals(1.0, authorizationCount("participant_read", "granted"));
        assertEquals(1L, registry.get(CourseAuthorizationMetrics.COURSES_CALL)
                .tag("permission", "participant_read").timer().count());
        verify(gateway).get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID);
    }

    @Test
    void withoutOrganizationTheCoursesCallStaysFailClosed() throws Exception {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), ""))
                .thenThrow(notFound(COURSES_MISSING_COHORT));
        ExecutorService noOrganization = Executors.newSingleThreadExecutor();
        try {
            Boolean granted = noOrganization.submit(
                    () -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ)).get();
            assertFalse(granted);
            verify(gateway).get(ServiceTarget.COURSES, MEMBERSHIP,
                    CourseMembershipResponse.class, COHORT, student.subjectId(), "");
        } finally {
            noOrganization.shutdownNow();
        }
    }

    @Test
    void withoutOrganizationTheRankingAndPublicDetailCallsSendItBlank() throws Exception {
        // A service may still call without the organization (P9 keeps it optional), and then the
        // cohort query carries organization_id= empty: Courses ignores it today and would answer
        // 404 for a foreign cohort once it scopes by organization, which is a denial, not a 503.
        AuthenticatedActor service = new AuthenticatedActor("ranking-service", Set.of("MS"));
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, ""))
                .thenThrow(notFound(COURSES_MISSING_COHORT));
        ExecutorService noOrganization = Executors.newSingleThreadExecutor();
        try {
            assertFalse(noOrganization.submit(
                    () -> adapter.hasAccess(service, COHORT, CourseAccessScope.RANKING_READ)).get());
            assertFalse(noOrganization.submit(
                    () -> adapter.hasAccess(service, COHORT, CourseAccessScope.COHORT_IN_ORGANIZATION)).get());
            verify(gateway, times(2))
                    .get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, "");
        } finally {
            noOrganization.shutdownNow();
        }
    }

    @Test
    void rankingChecksActiveCohortWithAccountingServiceToken() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(cohortResponse(COHORT, "ACTIVE", true));
        assertTrue(adapter.hasAccess(new AuthenticatedActor("ranking-service", Set.of("MS")), COHORT,
                CourseAccessScope.RANKING_READ));
        verify(gateway).get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID);
    }

    @Test
    void rankingRejectsDraftArchivedAndInactiveCohorts() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(cohortResponse(COHORT, "DRAFT", true))
                .thenReturn(cohortResponse(COHORT, "ARCHIVED", true))
                .thenReturn(cohortResponse(COHORT, "ACTIVE", false));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
        }
    }

    @Test
    void malformedRankingCohortResponseFailsClosed() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(cohortResponse(OTHER, "ACTIVE", true))
                .thenReturn(cohortResponse(COHORT, null, true))
                .thenReturn(cohortResponse(COHORT, "SUSPENDED", true));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
    }

    @Test
    void rankingWithoutCohortAnswerOrIdFailsClosed() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(null)
                .thenReturn(cohortResponse(null, "ACTIVE", true));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
    }

    @Test
    void missingCohortNeverGrantsTeachingAndNeverLooksForAnArchivedAccount() {
        AuthenticatedActor professor = new AuthenticatedActor(STUDENT_ID, Set.of("PROFESSOR"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, professor.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(COURSES_MISSING_COHORT));

        assertFalse(adapter.hasAccess(professor, COHORT, CourseAccessScope.TEACHING));
        verifyNoInteractions(accounts);
    }

    @Test
    void aNotFoundWithoutTheCoursesAnswerIsAnAvailabilityFailure() {
        // NOT_FOUND without the HTTP answer behind it: there is no type to read, so it is not a missing cohort.
        GatewayCallException withoutAnswer = new GatewayCallException(new GatewayCallException.Details(
                GatewayCallException.Reason.NOT_FOUND, "Courses", "GET " + MEMBERSHIP, 404, "test failure"), null);
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(withoutAnswer);

        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        verifyNoInteractions(accounts);
    }

    @Test
    void missingRankingCohortIsDeniedAndServiceFailureIsUnavailable() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(COURSES_MISSING_COHORT))
                .thenThrow(failure(GatewayCallException.Reason.FORBIDDEN));
        assertFalse(adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
    }

    @Test
    void cohortInOrganizationIsGrantedForAnyStatusOfTheFoundCohort() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(cohortResponse(COHORT, "ARCHIVED", false));
        AuthenticatedActor admin = new AuthenticatedActor("admin-1", Set.of("ADMIN"));
        assertTrue(adapter.hasAccess(admin, COHORT, CourseAccessScope.COHORT_IN_ORGANIZATION));
        assertEquals(1.0, authorizationCount("cohort_in_organization", "granted"));
    }

    @Test
    void cohortOfAnotherOrganizationIsDeniedBecauseCoursesAnswersNotFound() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(COURSES_MISSING_COHORT));
        AuthenticatedActor admin = new AuthenticatedActor("admin-1", Set.of("ADMIN"));
        assertFalse(adapter.hasAccess(admin, COHORT, CourseAccessScope.COHORT_IN_ORGANIZATION));
        assertEquals(1.0, authorizationCount("cohort_in_organization", "denied"));
    }

    @Test
    void cohortInOrganizationFailsClosedOnMalformedAnswersAndServiceFailures() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(null)
                .thenReturn(cohortResponse(OTHER, "ACTIVE", true))
                .thenThrow(notFound(GATEWAY_NO_ROUTE));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.COHORT_IN_ORGANIZATION));
        }
    }

    @Test
    void missingGatewayRouteIsAnAvailabilityFailureForRanking() {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(notFound(GATEWAY_NO_ROUTE));
        assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.RANKING_READ));
    }

    @Test
    void missingActorIsDeniedWithoutCallingCourses() {
        // AuthenticatedActor already rejects a blank subject; a request without identity arrives as null.
        assertFalse(adapter.hasAccess(null, COHORT, CourseAccessScope.PARTICIPANT_READ));
        assertFalse(adapter.hasAccess(null, COHORT, CourseAccessScope.TEACHING));
        verifyNoInteractions(gateway, accounts);
        assertEquals(1.0, authorizationCount("participant_read", "denied"));
        assertEquals(1.0, authorizationCount("teaching", "denied"));
    }

    /**
     * Fija el resultado, no la clausula que lo produce: una cohorte nula tambien
     * la rechaza canonicalCohortId mas abajo, con la misma excepcion, asi que
     * este test no distingue si el chequeo de null en el adapter existe.
     */
    @Test
    void membershipWithoutCohortOrReadFlagFailsClosed() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(null)
                .thenReturn(new CourseMembershipResponse(null, "STUDENT", true))
                .thenReturn(new CourseMembershipResponse(COHORT, "STUDENT", null));
        for (int attempt = 0; attempt < 3; attempt++) {
            assertUnavailable(() -> adapter.hasAccess(student, COHORT, CourseAccessScope.PARTICIPANT_READ));
        }
        assertEquals(3.0, authorizationCount("participant_read", "unavailable"));
        verifyNoInteractions(accounts);
    }

    @Test
    void deniedMembershipOfANonStudentNeverLooksForAnArchivedAccount() {
        AuthenticatedActor professor = new AuthenticatedActor(STUDENT_ID, Set.of("PROFESSOR"));
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, professor.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));

        assertFalse(adapter.hasAccess(professor, COHORT, CourseAccessScope.PARTICIPANT_READ));
        verifyNoInteractions(accounts);
    }

    @Test
    void invalidCohortNeverCallsCourses() {
        assertFalse(adapter.hasAccess(student, "not-a-uuid", CourseAccessScope.PARTICIPANT_READ));
        verifyNoInteractions(gateway);
    }

    private boolean adapterHasMembership(CourseMembershipResponse response, CourseAccessScope scope) {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, student.subjectId(), TestOrganizations.TEST_ORGANIZATION_ID)).thenReturn(response);
        return adapter.hasAccess(student, COHORT, scope);
    }

    private double authorizationCount(String permission, String result) {
        return registry.get(CourseAuthorizationMetrics.AUTHORIZATION)
                .tag("permission", permission).tag("result", result).counter().count();
    }

    private CourseCohortResponse cohortResponse(String id, String status, boolean active) {
        return new CourseCohortResponse(id, status, active);
    }

    private GatewayCallException failure(GatewayCallException.Reason reason) {
        return new GatewayCallException(new GatewayCallException.Details(reason, "Courses", "GET " + MEMBERSHIP,
                null, "test failure"), null);
    }

    private GatewayCallException notFound(String problem) {
        RestClientResponseException response = new RestClientResponseException("not found", 404, "Not Found",
                null, problem.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8);
        return new GatewayCallException(new GatewayCallException.Details(GatewayCallException.Reason.NOT_FOUND,
                "Courses", "GET " + COHORT_PATH, 404, "test failure"), response);
    }

    private void assertUnavailable(Runnable action) {
        AccountAccessDeniedException exception = assertThrows(AccountAccessDeniedException.class, action::run);
        assertEquals(AccountAccessDeniedException.Reason.DEPENDENCY_UNAVAILABLE, exception.getReason());
    }
}
