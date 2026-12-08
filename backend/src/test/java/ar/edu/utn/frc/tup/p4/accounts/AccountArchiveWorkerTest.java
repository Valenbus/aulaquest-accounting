package ar.edu.utn.frc.tup.p4.accounts;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.CohortArchiveIncompleteException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveUnit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveWorkerImpl;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Traversal and completion decisions without assuming another module's behavior. */
class AccountArchiveWorkerTest {
    private AccountAccessService accounts;
    private AccountArchiveUnit unit;
    private CohortArchiveControl control;
    private AccountLifecycleAudit audit;
    private AccountArchiveWorkerImpl worker;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AccountLifecycleMetrics metrics = new AccountLifecycleMetrics(registry);
    private CohortArchiveWork work;

    @BeforeEach
    void setUp() {
        accounts = mock(AccountAccessService.class);
        unit = mock(AccountArchiveUnit.class);
        control = mock(CohortArchiveControl.class);
        audit = mock(AccountLifecycleAudit.class);
        worker = new AccountArchiveWorkerImpl(accounts, unit, control, audit, metrics);
        work = new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "cohort", Instant.parse("2026-12-20T20:00:00Z"));
    }

    @Test
    void stableCursorTraversesEveryBatchAndCompletesAfterVerification() {
        UUID first = UUID.randomUUID();
        UUID second = UUID.randomUUID();
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of(first, second));
        when(accounts.findAccountIdsByCohort("cohort", second, 50)).thenReturn(List.of());
        when(control.completeIfArchived("cohort")).thenReturn(true);
        worker.runCohort("cohort");
        verify(unit).archive(first, work.archivedAt());
        verify(unit).archive(second, work.archivedAt());
        verify(control).completeIfArchived("cohort");
    }

    @Test
    void aFailedAccountDoesNotPreventFollowingAccountsAndLeavesJobPending() {
        UUID first = UUID.randomUUID();
        UUID failing = UUID.randomUUID();
        UUID third = UUID.randomUUID();
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of(first, failing, third));
        when(accounts.findAccountIdsByCohort("cohort", third, 50)).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new IllegalStateException("inventory failed"))
                .when(unit).archive(failing, work.archivedAt());

        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));

        verify(unit).archive(first, work.archivedAt());
        verify(unit).archive(failing, work.archivedAt());
        verify(unit).archive(third, work.archivedAt());
        verify(control).completeIfArchived("cohort");
        verify(audit).cohortArchiveIncomplete("cohort", 1);
    }

    @Test
    void verificationFailureCannotDeclareCompleted() {
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of());
        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));
    }

    @Test
    void completedCohortDoesNotTraverseAccounts() {
        worker.runCohort("cohort");
        verifyNoInteractions(accounts, unit);
    }

    @Test
    void completedCohortIsAudited() {
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of());
        when(control.completeIfArchived("cohort")).thenReturn(true);
        worker.runCohort("cohort");
        verify(audit).cohortArchived("cohort");
        verify(audit, never()).cohortArchiveIncomplete("cohort", 0);
    }

    @Test
    void incompleteCohortIsAuditedAsRejected() {
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of());
        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));
        verify(audit).cohortArchiveIncomplete("cohort", 0);
        verify(audit, never()).cohortArchived("cohort");
    }

    @Test
    void failedAccountLeavesAnIncompleteCohortLine() {
        UUID first = UUID.randomUUID();
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of(first));
        org.mockito.Mockito.doThrow(new IllegalStateException("inventory failed"))
                .when(unit).archive(first, work.archivedAt());
        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));
        verify(audit).cohortArchiveIncomplete("cohort", 1);
    }

    @Test
    void everyFailedAccountIsCountedInEachRun() {
        UUID failing = UUID.randomUUID();
        when(control.pendingWork("cohort")).thenReturn(Optional.of(work));
        when(accounts.findAccountIdsByCohort("cohort", null, 50)).thenReturn(List.of(failing));
        when(accounts.findAccountIdsByCohort("cohort", failing, 50)).thenReturn(List.of());
        org.mockito.Mockito.doThrow(new IllegalStateException("inventory failed"))
                .when(unit).archive(failing, work.archivedAt());

        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));
        assertThrows(CohortArchiveIncompleteException.class, () -> worker.runCohort("cohort"));

        // A stuck account keeps the series going up, run after run (#511, COIN-04).
        org.junit.jupiter.api.Assertions.assertEquals(2,
                registry.get(AccountLifecycleMetrics.ARCHIVE_FAILURES).counter().count());
    }
}
