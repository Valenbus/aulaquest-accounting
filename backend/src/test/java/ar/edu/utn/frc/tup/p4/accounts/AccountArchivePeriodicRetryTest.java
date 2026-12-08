package ar.edu.utn.frc.tup.p4.accounts;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.AccountArchiveRecoveryDispatcher;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.tracing.Tracer;
import io.micrometer.tracing.propagation.Propagator;
import org.junit.jupiter.api.Test;
import org.springframework.core.task.SyncTaskExecutor;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Un archivado que quedo PENDING se reintenta solo, sin esperar un reinicio
 * (plan de resiliencia, 6.11).
 */
class AccountArchivePeriodicRetryTest {
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final AccountArchiveWorker worker = mock(AccountArchiveWorker.class);
    private final CohortArchiveControl control = mock(CohortArchiveControl.class);
    private final AccountArchiveRecoveryDispatcher dispatcher = new AccountArchiveRecoveryDispatcher(worker, control,
            new TracePropagation(Tracer.NOOP, Propagator.NOOP), new SyncTaskExecutor(), new AccountLifecycleMetrics(registry));

    @Test
    void retriesEveryPendingCohortEvenIfOneFailsAgain() {
        when(control.pendingWork()).thenReturn(List.of(new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "first", Instant.now()),
                new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "second", Instant.now())));
        doThrow(new IllegalStateException("still failing")).when(worker).runCohort("first");

        assertDoesNotThrow(dispatcher::retryPending);

        verify(worker).runCohort("first");
        verify(worker).runCohort("second");
    }

    @Test
    void withNothingPendingItDoesNothing() {
        when(control.pendingWork()).thenReturn(List.of());

        dispatcher.retryPending();

        verifyNoInteractions(worker);
    }

    @Test
    void runsPeriodicallyWithAConfigurableDelayThatStartsAfterTheStartupRecovery() throws NoSuchMethodException {
        Scheduled scheduled = AccountArchiveRecoveryDispatcher.class.getMethod("retryPending")
                .getAnnotation(Scheduled.class);

        assertNotNull(scheduled, "retryPending must be a scheduled job");
        assertEquals("${app.accounts.archive-retry-fixed-delay:300000}", scheduled.fixedDelayString());
        assertEquals(scheduled.fixedDelayString(), scheduled.initialDelayString());
    }

    @Test
    void theGaugeKeepsTheCohortsThatStayPendingAfterTheCheck() {
        when(control.pendingWork()).thenReturn(List.of(new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "first", Instant.now()),
                new CohortArchiveWork(TestOrganizations.TEST_ORGANIZATION_ID, "second", Instant.now())));
        doThrow(new IllegalStateException("still failing")).when(worker).runCohort("first");

        dispatcher.retryPending();
        assertEquals(1, registry.get(AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS).gauge().value());

        when(control.pendingWork()).thenReturn(List.of());
        dispatcher.retryPending();
        assertEquals(0, registry.get(AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS).gauge().value());
    }
}
