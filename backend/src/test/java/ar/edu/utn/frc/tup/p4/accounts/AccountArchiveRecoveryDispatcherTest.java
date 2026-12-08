package ar.edu.utn.frc.tup.p4.accounts;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAccepted;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveRecoveryDispatcher;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.core.task.SyncTaskExecutor;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Startup and post-commit wakeup leave failed jobs durable for another run. */
class AccountArchiveRecoveryDispatcherTest {
    private final TracePropagation tracing = new TracePropagation(Tracer.NOOP, Propagator.NOOP);

    @Test
    void acceptedWorkIsQueuedWithItsOrganizationAndFailuresLeaveTheJobPending() {
        AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
        CohortArchiveControl control = mock(CohortArchiveControl.class);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AtomicReference<String> workerOrganization = new AtomicReference<>();
        AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control, tracing,
                new TaskExecutorAdapter(queued::set), new AccountLifecycleMetrics(new SimpleMeterRegistry()));
        org.mockito.Mockito.doAnswer(invocation -> {
            workerOrganization.set(OrganizationContext.require());
            throw new IllegalStateException("collaborator unavailable");
        }).when(worker).runCohort("cohort");

        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            assertDoesNotThrow(() -> dispatcher.afterAcceptance(new CohortArchiveAccepted("cohort")));
        }

        verifyNoInteractions(worker);
        assertNotNull(queued.get());
        assertDoesNotThrow(queued.get()::run);
        verify(worker).runCohort("cohort");
        assertEquals(TestOrganizations.TEST_ORGANIZATION_ID, workerOrganization.get());
    }

    @Test
    void rejectedDispatchReturnsAndLeavesRecoveryToTheScheduledJob() {
        AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
        CohortArchiveControl control = mock(CohortArchiveControl.class);
        AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control, tracing,
                task -> {
                    throw new TaskRejectedException("queue full");
                }, new AccountLifecycleMetrics(new SimpleMeterRegistry()));

        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            assertDoesNotThrow(() -> dispatcher.afterAcceptance(new CohortArchiveAccepted("cohort")));
        }

        verifyNoInteractions(worker);
    }

    @Test
    void jobFour_startupRecoveryRunsOnTheArchiveExecutorNotOnTheReadyThread() {
        AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
        CohortArchiveControl control = mock(CohortArchiveControl.class);
        AtomicReference<Runnable> queued = new AtomicReference<>();
        AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control, tracing,
                new TaskExecutorAdapter(queued::set), new AccountLifecycleMetrics(new SimpleMeterRegistry()));
        when(control.pendingWork()).thenReturn(
                List.of(new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "big", Instant.now())));

        dispatcher.afterStartup();

        verifyNoInteractions(worker, control);
        queued.get().run();
        verify(worker).runCohort("big");
    }

    @Test
    void jobFour_aRejectedStartupRecoveryIsLeftToTheScheduledRetry() {
        AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
        CohortArchiveControl control = mock(CohortArchiveControl.class);
        AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control, tracing,
                task -> {
                    throw new TaskRejectedException("queue full");
                }, new AccountLifecycleMetrics(new SimpleMeterRegistry()));

        assertDoesNotThrow(dispatcher::afterStartup);
        verifyNoInteractions(worker, control);
    }

    @Test
    void startupVisitsAllDurablePendingJobsEvenIfOneFails() {
        AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
        CohortArchiveControl control = mock(CohortArchiveControl.class);
        AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control, tracing,
                new SyncTaskExecutor(), new AccountLifecycleMetrics(new SimpleMeterRegistry()));
        when(control.pendingWork()).thenReturn(List.of(new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "first", Instant.now()),
                new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "second", Instant.now())));
        doThrow(new IllegalStateException("temporary failure")).when(worker).runCohort("first");
        assertDoesNotThrow(dispatcher::afterStartup);
        verify(worker).runCohort("first");
        verify(worker).runCohort("second");
    }
}
