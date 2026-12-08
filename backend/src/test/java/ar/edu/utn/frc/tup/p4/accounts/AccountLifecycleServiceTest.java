package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountEnrollmentConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountReservationsRemainException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationResources;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CurrentEnrollmentPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountLifecycleServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.transaction.PlatformTransactionManager;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Account orchestration with explicit test doubles for collaborators and infrastructure. */
class AccountLifecycleServiceTest {
    private final AccountKey key = new AccountKey("student", "cohort");
    private AccountAccessService accounts;
    private LifeParametersProvider parameters;
    private InitialLivesPort initialLives;
    private AccountDeactivationResources deactivationResources;
    private AccountInventoryPort inventory;
    private AccountEventClaimPort claims;
    private CohortEnrollmentGuardPort cohorts;
    private CurrentEnrollmentPort enrollments;
    private AccountLifecycleServiceImpl service;
    private StudentAccount account;
    private AccountLifecycleAudit audit;
    private AccountLifecycleMetrics metrics;
    private PlatformTransactionManager transactions;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountAccessService.class);
        parameters = mock(LifeParametersProvider.class);
        initialLives = mock(InitialLivesPort.class);
        deactivationResources = mock(AccountDeactivationResources.class);
        inventory = mock(AccountInventoryPort.class);
        claims = mock(AccountEventClaimPort.class);
        cohorts = mock(CohortEnrollmentGuardPort.class);
        enrollments = mock(CurrentEnrollmentPort.class);
        account = mock(StudentAccount.class);
        audit = mock(AccountLifecycleAudit.class);
        metrics = mock(AccountLifecycleMetrics.class);
        transactions = mock(PlatformTransactionManager.class);
        service = new AccountLifecycleServiceImpl(accounts, parameters, initialLives, deactivationResources,
                TestProviders.of(AccountInventoryPort.class, inventory), claims, cohorts, enrollments, audit, metrics,
                transactions);
        when(claims.claim(any(), any(), any())).thenReturn(true);
    }

    @Test
    void newEnrollmentCreatesZeroStateAccountAndInitializesLivesOnce() {
        LifeParameters snapshot = new LifeParameters(2, 3, 4);
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(snapshot);
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.empty());
        when(accounts.create(key, "enrollment", "courses")).thenReturn(account);
        assertEquals(AccountLifecycleResult.CREATED, service.enroll(enrolled("event-1", "enrollment")));
        verify(claims).claim("event-1", "STUDENT_ENROLLED", "courses");
        verify(cohorts).requireOpen("cohort");
        verify(enrollments).requireCurrent(key, "enrollment");
        verify(accounts).create(key, "enrollment", "courses");
        verify(initialLives).initialize(account, snapshot, "enrollment");
        verify(accounts).saveLocked(account);
        verifyNoInteractions(deactivationResources, inventory);
    }

    @Test
    void sameEnrollmentWithAnotherEventHasNoSecondCredit() {
        existing(true, null, "enrollment");
        assertEquals(AccountLifecycleResult.ALREADY_ACTIVE, service.enroll(enrolled("event-2", "enrollment")));
        verifyNoInteractions(initialLives, parameters, inventory);
        verify(accounts, never()).create(any(), any(), any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void alreadyClaimedEventDoesNothing() {
        // A claimed enrollment already created its account: Courses is not asked again.
        existing(true, null, "enrollment");
        when(claims.claim("event-1", "STUDENT_ENROLLED", "courses")).thenReturn(false);
        assertEquals(AccountLifecycleResult.ALREADY_PROCESSED, service.enroll(enrolled("event-1", "enrollment")));
        verifyNoInteractions(parameters, initialLives, cohorts, enrollments);
        verify(accounts, never()).lockByKey(any());
    }

    @Test
    void missingParametersPreventAccountCreation() {
        when(parameters.freshForCohort(key.courseCohortId())).thenThrow(new LifeParametersUnavailableException());
        assertThrows(LifeParametersUnavailableException.class, () -> service.enroll(enrolled("event-1", "enrollment")));
        verify(accounts, never()).create(any(), any(), any());
        verifyNoInteractions(initialLives);
    }

    @Test
    void coursesIsAskedBeforeTheTransactionOpens() {
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 4));
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.empty());
        when(accounts.create(key, "enrollment", "courses")).thenReturn(account);

        service.enroll(enrolled("event-1", "enrollment"));

        org.mockito.InOrder order = inOrder(parameters, transactions, cohorts);
        order.verify(parameters).freshForCohort(key.courseCohortId());
        order.verify(transactions).getTransaction(any());
        order.verify(cohorts).requireOpen("cohort");
    }

    @Test
    void withoutCoursesNoTransactionIsOpenedAndNothingIsClaimed() {
        when(parameters.freshForCohort(key.courseCohortId())).thenThrow(new LifeParametersUnavailableException());

        assertThrows(LifeParametersUnavailableException.class, () -> service.enroll(enrolled("event-1", "enrollment")));

        verifyNoInteractions(transactions, claims, cohorts);
    }

    @Test
    void anInvalidEnrollmentIsRejectedWithoutAskingCourses() {
        assertThrows(InvalidAccountLifecycleEventException.class, () -> service.enroll(null));

        verifyNoInteractions(parameters, accounts, transactions);
    }

    @Test
    void failedInitialCreditPropagatesBeforeCompletion() {
        LifeParameters snapshot = new LifeParameters(2, 3, 4);
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(snapshot);
        when(accounts.create(key, "enrollment", "courses")).thenReturn(account);
        org.mockito.Mockito.doThrow(new IllegalStateException("ledger failed"))
                .when(initialLives).initialize(account, snapshot, "enrollment");
        assertThrows(IllegalStateException.class, () -> service.enroll(enrolled("event-1", "enrollment")));
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void archivedCohortRejectsEnrollmentBeforeAnyAccountWrite() {
        // Courses is asked first, outside the transaction; the archive guard still stops the write.
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 4));
        org.mockito.Mockito.doThrow(new AccountArchivedException()).when(cohorts).requireOpen("cohort");
        assertThrows(AccountArchivedException.class, () -> service.enroll(enrolled("event-1", "enrollment")));
        verify(accounts, never()).create(any(), any(), any());
        verify(accounts, never()).lockByKey(any());
        verifyNoInteractions(initialLives);
    }

    @Test
    void activeAccountWithDifferentEnrollmentIsConflict() {
        existing(true, null, "old-enrollment");
        assertThrows(AccountEnrollmentConflictException.class,
                () -> service.enroll(enrolled("event-2", "new-enrollment")));
        verify(accounts, never()).saveLocked(any());
        verifyNoInteractions(initialLives, inventory);
    }

    @Test
    void reactivationDelegatesInventoryWithoutCreditingLives() {
        existing(false, AccountDeletionReason.STUDENT_UNENROLLED, "old-enrollment");
        assertEquals(AccountLifecycleResult.REACTIVATED,
                service.enroll(enrolled("event-2", "new-enrollment")));
        verify(account).reactivate("new-enrollment");
        verify(inventory).reactivate(account);
        verify(accounts).saveLocked(account);
        verifyNoInteractions(initialLives, parameters);
    }

    @Test
    void inventoryFailureStopsReactivation() {
        existing(false, AccountDeletionReason.STUDENT_UNENROLLED, "old-enrollment");
        org.mockito.Mockito.doThrow(new IllegalStateException("inventory failed")).when(inventory).reactivate(account);
        assertThrows(IllegalStateException.class, () -> service.enroll(enrolled("event-2", "new-enrollment")));
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void archivedAccountCannotReactivate() {
        existing(false, AccountDeletionReason.COURSE_ARCHIVED, "old-enrollment");
        assertThrows(AccountArchivedException.class, () -> service.enroll(enrolled("event-2", "new-enrollment")));
        verifyNoInteractions(inventory, initialLives);
    }

    @Test
    void deactivationReleasesResourcesBeforeChangingAccountState() {
        lockedForUnenrollment(true, null, "enrollment", BigDecimal.ZERO, 0);
        assertEquals(AccountLifecycleResult.DEACTIVATED, service.unenroll(unenrolled("event-3", "enrollment")));
        org.mockito.InOrder order = inOrder(deactivationResources, account, accounts);
        order.verify(deactivationResources).release(account, AccountDeactivationContext.unenrolled("event-3", "courses"));
        order.verify(account).deactivate(AccountDeletionReason.STUDENT_UNENROLLED, Instant.parse("2026-09-13T23:40:00Z"));
        order.verify(accounts).saveLocked(account);
        verifyNoInteractions(initialLives);
    }

    @Test
    void failedReleaseNeverMarksInactive() {
        lockedForUnenrollment(true, null, "enrollment", BigDecimal.ZERO, 0);
        org.mockito.Mockito.doThrow(new IllegalStateException("hold failure"))
                .when(deactivationResources).release(eq(account), any());
        assertThrows(IllegalStateException.class, () -> service.unenroll(unenrolled("event-3", "enrollment")));
        verify(deactivationResources).release(eq(account), any());
        verify(account, never()).deactivate(any(), any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void collaboratorCannotReportSuccessWhileReservationsRemain() {
        lockedForUnenrollment(true, null, "enrollment", BigDecimal.ONE, 1);
        org.mockito.Mockito.doThrow(new AccountReservationsRemainException())
                .when(deactivationResources).release(eq(account), any());
        assertThrows(AccountReservationsRemainException.class,
                () -> service.unenroll(unenrolled("event-3", "enrollment")));
        verify(account, never()).releaseReservedBalance(any());
        verify(account, never()).releaseReservedLife();
        verify(account, never()).deactivate(any(), any());
        verify(accounts, never()).saveLocked(any());
    }

    @Test
    void repeatedUnenrollmentHasNoSecondRelease() {
        lockedForUnenrollment(false, AccountDeletionReason.STUDENT_UNENROLLED, "enrollment", BigDecimal.ZERO, 0);
        assertEquals(AccountLifecycleResult.ALREADY_INACTIVE, service.unenroll(unenrolled("event-4", "enrollment")));
        verifyNoInteractions(deactivationResources, inventory);
    }

    @Test
    void oldUnenrollmentCannotDeactivateNewEnrollment() {
        lockedForUnenrollment(true, null, "new-enrollment", BigDecimal.ZERO, 0);
        assertThrows(AccountEnrollmentConflictException.class,
                () -> service.unenroll(unenrolled("old-event", "old-enrollment")));
        verifyNoInteractions(deactivationResources, inventory);
    }

    @Test
    void unenrollmentBeforeCreationRemainsRecoverable() {
        when(accounts.lockByKey(key)).thenThrow(new AccountNotFoundException("student", "cohort"));
        assertThrows(AccountNotFoundException.class, () -> service.unenroll(unenrolled("event-3", "enrollment")));
        verify(claims).claim("event-3", "STUDENT_UNENROLLED", "courses");
        verifyNoInteractions(deactivationResources, inventory);
    }

    @Test
    void archivedAccountRemainsArchived() {
        lockedForUnenrollment(false, AccountDeletionReason.COURSE_ARCHIVED, "enrollment", BigDecimal.ZERO, 0);
        assertEquals(AccountLifecycleResult.ALREADY_ARCHIVED,
                service.unenroll(unenrolled("event-4", "enrollment")));
        verifyNoInteractions(deactivationResources, inventory);
    }

    @Test
    void validationTypeIsOptionalButBoundedWhenPresent() {
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(new LifeParameters(1, 3, 3));
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.empty());
        when(accounts.create(any(), any(), any())).thenReturn(account);

        assertEquals(AccountLifecycleResult.CREATED, service.enroll(new StudentEnrolledEvent("event",
                "STUDENT_ENROLLED", key, "enrollment", "courses", null, Instant.now())));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event-2", "STUDENT_ENROLLED", key, "enrollment",
                        "courses", " ", Instant.now())));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event-3", "STUDENT_ENROLLED", key, "enrollment",
                        "courses", "X".repeat(129), Instant.now())));
    }

    @Test
    void malformedEventIsRejectedBeforeClaim() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event", "OTHER", key, "enrollment", "courses",
                        "ROSTER_VALIDATED", Instant.now())));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.unenroll(new StudentUnenrolledEvent("event", "STUDENT_UNENROLLED", key, "",
                        "courses", Instant.now())));
        verifyNoInteractions(claims);
    }

    @Test
    void enrollmentWithoutDateOrIdentifiersIsRejectedBeforeAskingCourses() {
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event", "STUDENT_ENROLLED", key, "enrollment",
                        "courses", null, null)));
        InvalidAccountLifecycleEventException withoutId = assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent(null, "STUDENT_ENROLLED", key, "enrollment",
                        "courses", null, Instant.now())));
        InvalidAccountLifecycleEventException withoutProducer = assertThrows(
                InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event", "STUDENT_ENROLLED", key, "enrollment",
                        " ", null, Instant.now())));
        assertEquals("Invalid eventId", withoutId.getMessage());
        assertEquals("Invalid producer", withoutProducer.getMessage());
        verifyNoInteractions(parameters, claims, accounts);
    }

    @Test
    void alreadyClaimedUnenrollmentDoesNothing() {
        when(claims.claim("event-5", "STUDENT_UNENROLLED", "courses")).thenReturn(false);
        assertEquals(AccountLifecycleResult.ALREADY_PROCESSED,
                service.unenroll(unenrolled("event-5", "enrollment")));
        verifyNoInteractions(accounts, deactivationResources, inventory, audit);
        verify(metrics).processed(AccountLifecycleMetrics.Action.UNENROLL, AccountLifecycleResult.ALREADY_PROCESSED);
    }

    @Test
    void malformedUnenrollmentIsRejectedBeforeClaim() {
        assertThrows(InvalidAccountLifecycleEventException.class, () -> service.unenroll(null));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.unenroll(new StudentUnenrolledEvent("event", "STUDENT_ENROLLED", key, "enrollment",
                        "courses", Instant.now())));
        assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.unenroll(new StudentUnenrolledEvent("event", "STUDENT_UNENROLLED", key, "enrollment",
                        "courses", null)));
        verifyNoInteractions(claims, accounts);
    }

    @Test
    void eventWithoutAccountKeyIsRejectedBeforeClaim() {
        InvalidAccountLifecycleEventException enrollment = assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event", "STUDENT_ENROLLED", null, "enrollment",
                        "courses", null, Instant.now())));
        InvalidAccountLifecycleEventException unenrollment = assertThrows(
                InvalidAccountLifecycleEventException.class,
                () -> service.unenroll(new StudentUnenrolledEvent("event", "STUDENT_UNENROLLED", null, "enrollment",
                        "courses", Instant.now())));
        assertEquals("Account key is required", enrollment.getMessage());
        assertEquals("Account key is required", unenrollment.getMessage());
        verifyNoInteractions(claims, accounts);
    }

    @Test
    void identifiersLongerThanTheColumnAreRejected() {
        InvalidAccountLifecycleEventException failure = assertThrows(InvalidAccountLifecycleEventException.class,
                () -> service.enroll(new StudentEnrolledEvent("event", "STUDENT_ENROLLED", key, "E".repeat(37),
                        "courses", null, Instant.now())));
        assertEquals("Invalid enrollmentId", failure.getMessage());
        verifyNoInteractions(claims, accounts);
    }

    @Test
    void identifiersAsLongAsTheColumnAreAccepted() {
        String enrollment = "E".repeat(36);
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 4));
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.empty());
        when(accounts.create(key, enrollment, "courses")).thenReturn(account);
        assertEquals(AccountLifecycleResult.CREATED, service.enroll(enrolled("event", enrollment)));
        verify(accounts).create(key, enrollment, "courses");
    }

    @Test
    void inactiveAccountWithAnUnknownDeletionReasonIsNeverReactivatedNorDeactivatedAgain() {
        existing(false, null, "old-enrollment");
        assertThrows(IllegalStateException.class, () -> service.enroll(enrolled("event-6", "new-enrollment")));
        verify(account, never()).reactivate(any());
        lockedForUnenrollment(false, null, "enrollment", BigDecimal.ZERO, 0);
        assertThrows(IllegalStateException.class, () -> service.unenroll(unenrolled("event-7", "enrollment")));
        verify(account, never()).deactivate(any(), any());
        verify(accounts, never()).saveLocked(any());
        verifyNoInteractions(deactivationResources, inventory, audit);
    }

    @Test
    void creationIsAuditedWithItsInitialLivesAndCounted() {
        when(parameters.freshForCohort(key.courseCohortId())).thenReturn(new LifeParameters(2, 3, 4));
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.empty());
        when(accounts.create(key, "enrollment", "courses")).thenReturn(account);
        service.enroll(enrolled("event-1", "enrollment"));
        verify(audit).created(account, "event-1", "courses", 3);
        verify(metrics).processed(AccountLifecycleMetrics.Action.ENROLL, AccountLifecycleResult.CREATED);
    }

    @Test
    void reactivationIsAuditedAndCounted() {
        existing(false, AccountDeletionReason.STUDENT_UNENROLLED, "old-enrollment");
        service.enroll(enrolled("event-2", "new-enrollment"));
        verify(audit).reactivated(account, "event-2", "courses");
        verify(metrics).processed(AccountLifecycleMetrics.Action.ENROLL, AccountLifecycleResult.REACTIVATED);
    }

    @Test
    void deactivationIsAuditedAndCounted() {
        lockedForUnenrollment(true, null, "enrollment", BigDecimal.ZERO, 0);
        service.unenroll(unenrolled("event-3", "enrollment"));
        verify(audit).deactivated(account, "event-3", "courses");
        verify(metrics).processed(AccountLifecycleMetrics.Action.UNENROLL, AccountLifecycleResult.DEACTIVATED);
    }

    @Test
    void eventsThatChangeNothingAreCountedButNotAudited() {
        when(claims.claim("event-1", "STUDENT_ENROLLED", "courses")).thenReturn(false);
        service.enroll(enrolled("event-1", "enrollment"));
        lockedForUnenrollment(false, AccountDeletionReason.STUDENT_UNENROLLED, "enrollment", BigDecimal.ZERO, 0);
        service.unenroll(unenrolled("event-4", "enrollment"));
        verify(metrics).processed(AccountLifecycleMetrics.Action.ENROLL, AccountLifecycleResult.ALREADY_PROCESSED);
        verify(metrics).processed(AccountLifecycleMetrics.Action.UNENROLL, AccountLifecycleResult.ALREADY_INACTIVE);
        verifyNoInteractions(audit);
    }

    @Test
    void failedEventIsNeitherAuditedNorCounted() {
        existing(true, null, "old-enrollment");
        assertThrows(AccountEnrollmentConflictException.class,
                () -> service.enroll(enrolled("event-2", "new-enrollment")));
        verifyNoInteractions(audit, metrics);
    }

    private void existing(boolean active, AccountDeletionReason reason, String enrollment) {
        when(accounts.findOptionalByKey(key)).thenReturn(Optional.of(account));
        when(accounts.lockByKey(key)).thenReturn(account);
        when(account.isActive()).thenReturn(active);
        when(account.getDeletionReason()).thenReturn(reason);
        when(account.getEnrollmentId()).thenReturn(enrollment);
    }

    private void lockedForUnenrollment(boolean active, AccountDeletionReason reason, String enrollment,
                                       BigDecimal reservedCoins, int reservedLives) {
        when(accounts.lockByKey(key)).thenReturn(account);
        when(account.isActive()).thenReturn(active);
        when(account.getDeletionReason()).thenReturn(reason);
        when(account.getEnrollmentId()).thenReturn(enrollment);
        when(account.getReservedBalance()).thenReturn(reservedCoins);
        when(account.getReservedLives()).thenReturn(reservedLives);
    }

    private StudentEnrolledEvent enrolled(String eventId, String enrollment) {
        return new StudentEnrolledEvent(eventId, "STUDENT_ENROLLED", key, enrollment, "courses",
                "ROSTER_VALIDATED", Instant.parse("2026-09-13T23:35:00Z"));
    }

    private StudentUnenrolledEvent unenrolled(String eventId, String enrollment) {
        return new StudentUnenrolledEvent(eventId, "STUDENT_UNENROLLED", key, enrollment, "courses",
                Instant.parse("2026-09-13T23:40:00Z"));
    }
}
