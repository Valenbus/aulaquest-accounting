package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveJobEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAcceptance;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAccepted;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.CohortArchiveControlService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Durable acceptance rules with a mocked storage boundary and person-8 claim. */
class CohortArchiveControlServiceTest {
    private CohortArchiveJobRepository jobs;
    private StudentAccountRepository accounts;
    private AccountEventClaimPort claims;
    private ApplicationEventPublisher events;
    private CohortArchiveControlService service;

    @BeforeEach
    void setUp() {
        jobs = mock(CohortArchiveJobRepository.class);
        accounts = mock(StudentAccountRepository.class);
        claims = mock(AccountEventClaimPort.class);
        events = mock(ApplicationEventPublisher.class);
        service = new CohortArchiveControlService(jobs, accounts, claims, events);
    }

    @Test
    void openCohortAllowsEnrollmentUnderItsControlLock() {
        when(jobs.lockOrCreate("cohort")).thenReturn(CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort"));
        service.requireOpen("cohort");
        verify(jobs).lockOrCreate("cohort");
    }

    @Test
    void pendingAndCompletedCohortsRejectEnrollment() {
        CohortArchiveJobEntity job = CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort");
        job.accept("event", Instant.now());
        when(jobs.lockOrCreate("cohort")).thenReturn(job);
        assertThrows(AccountArchivedException.class, () -> service.requireOpen("cohort"));
        job.complete(Instant.now());
        assertThrows(AccountArchivedException.class, () -> service.requireOpen("cohort"));
    }

    @Test
    void acceptingArchivePersistsPendingBeforePublishingWakeup() {
        CohortArchiveJobEntity job = CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort");
        when(claims.claim("event", "COURSE_COHORT_ARCHIVED", "courses")).thenReturn(true);
        when(jobs.lockOrCreate("cohort")).thenReturn(job);
        assertEquals(CohortArchiveAcceptance.ACCEPTED, service.accept(event()));
        verify(claims).claim("event", "COURSE_COHORT_ARCHIVED", "courses");
        assertEquals("event", job.getArchiveEventId());
        assertEquals(Instant.parse("2026-12-20T20:00:00Z"), job.getRequestedAt());
        verify(jobs).flush();
        verify(events).publishEvent(new CohortArchiveAccepted("cohort"));
    }

    @Test
    void duplicateEventCanWakePendingWorkWithoutClaimingAgain() {
        assertEquals(CohortArchiveAcceptance.ALREADY_PROCESSED, service.accept(event()));
        verifyNoInteractions(jobs, accounts);
        verify(events).publishEvent(new CohortArchiveAccepted("cohort"));
    }

    @Test
    void otherArchiveEventDoesNotResetPendingOrCompletedWork() {
        CohortArchiveJobEntity job = CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort");
        job.accept("first", Instant.parse("2026-12-20T20:00:00Z"));
        when(claims.claim("event", "COURSE_COHORT_ARCHIVED", "courses")).thenReturn(true);
        when(jobs.lockOrCreate("cohort")).thenReturn(job);
        assertEquals(CohortArchiveAcceptance.ALREADY_PENDING, service.accept(event()));
        assertEquals("first", job.getArchiveEventId());
        job.complete(Instant.now());
        assertEquals(CohortArchiveAcceptance.ALREADY_COMPLETED, service.accept(event()));
        verify(jobs, never()).flush();
    }

    @Test
    void completionRequiresNoRemainingUnarchivedAccount() {
        CohortArchiveJobEntity job = CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort");
        job.accept("event", Instant.now());
        when(jobs.lock("cohort")).thenReturn(Optional.of(job));
        when(accounts.hasUnarchivedAccounts("cohort")).thenReturn(true, false);
        assertFalse(service.completeIfArchived("cohort"));
        assertTrue(service.completeIfArchived("cohort"));
        assertTrue(service.completeIfArchived("cohort"));
        verify(jobs).flush();
    }

    @Test
    void openCohortIsNotCompletedAndNeverCountsItsAccounts() {
        when(jobs.lock("cohort")).thenReturn(Optional.of(CohortArchiveJobEntity.open(TestOrganizations.TEST_ORGANIZATION_ID, "cohort")));
        assertFalse(service.completeIfArchived("cohort"));
        verify(jobs, never()).flush();
        verifyNoInteractions(accounts);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.MethodSource("invalidArchiveEvents")
    void everyInvalidArchiveEventIsRejectedBeforeIdempotencyClaim(CourseCohortArchivedEvent invalid) {
        assertThrows(InvalidAccountLifecycleEventException.class, () -> service.accept(invalid));
        verifyNoInteractions(claims, jobs);
    }

    static java.util.stream.Stream<CourseCohortArchivedEvent> invalidArchiveEvents() {
        Instant now = Instant.parse("2026-12-20T20:00:00Z");
        String tooLong = "x".repeat(129);
        return java.util.stream.Stream.of(
                null,
                new CourseCohortArchivedEvent("event", "COURSE_COHORT_ARCHIVED", "cohort", "courses", null),
                new CourseCohortArchivedEvent(null, "COURSE_COHORT_ARCHIVED", "cohort", "courses", now),
                new CourseCohortArchivedEvent(tooLong, "COURSE_COHORT_ARCHIVED", "cohort", "courses", now),
                new CourseCohortArchivedEvent("event", "COURSE_COHORT_ARCHIVED", null, "courses", now),
                new CourseCohortArchivedEvent("event", "COURSE_COHORT_ARCHIVED", "cohort", " ", now),
                // processed_events.source_service es VARCHAR(60).
                new CourseCohortArchivedEvent("event", "COURSE_COHORT_ARCHIVED", "cohort", "p".repeat(61), now));
    }

    @Test
    void aProducerThatFillsItsColumnReachesTheIdempotencyClaim() {
        String producer = "p".repeat(60);
        when(claims.claim("event", "COURSE_COHORT_ARCHIVED", producer)).thenReturn(false);

        assertEquals(CohortArchiveAcceptance.ALREADY_PROCESSED, service.accept(new CourseCohortArchivedEvent(
                "event", "COURSE_COHORT_ARCHIVED", "cohort", producer, Instant.parse("2026-12-20T20:00:00Z"))));
        verify(claims).claim("event", "COURSE_COHORT_ARCHIVED", producer);
    }

    @Test
    void cohortWithoutArchiveJobIsNotCompleted() {
        when(jobs.lock("cohort")).thenReturn(Optional.empty());
        assertFalse(service.completeIfArchived("cohort"));
        verify(jobs, never()).flush();
    }

    @Test
    void blankIdentifierIsRejectedBeforeIdempotencyClaim() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.accept(new CourseCohortArchivedEvent(" ", "COURSE_COHORT_ARCHIVED", "cohort", "courses",
                        Instant.now())));
        verifyNoInteractions(claims, jobs);
    }

    @Test
    void invalidArchiveEventIsRejectedBeforeIdempotencyClaim() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.accept(new CourseCohortArchivedEvent("event", "OTHER", "cohort", "courses", Instant.now())));
        verifyNoInteractions(claims, jobs);
    }

    private CourseCohortArchivedEvent event() {
        return new CourseCohortArchivedEvent("event", "COURSE_COHORT_ARCHIVED", "cohort", "courses",
                Instant.parse("2026-12-20T20:00:00Z"));
    }
}
