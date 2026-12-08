package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The scheduled job only delegates to the reconciliation and tags its log lines. */
class CoinsReconciliationJobTest {

    private final BalanceReconciliationService reconciliation = mock(BalanceReconciliationService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinsReconciliationJob job = new CoinsReconciliationJob(reconciliation,
            new CoinsReconciliationMetrics(registry), 50);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("visits every account with the configured batch size and returns the summary")
    void delegatesWithConfiguredBatchSize() {
        CoinsReconciliationRunSummary summary = new CoinsReconciliationRunSummary(3, 2, 1, 0, List.of(),
                Instant.now(), Instant.now());
        AtomicReference<String> requestIdDuringRun = new AtomicReference<>();
        when(reconciliation.reconcileAll(50)).thenAnswer(invocation -> {
            requestIdDuringRun.set(MDC.get("requestId"));
            return summary;
        });

        assertSame(summary, job.run());
        verify(reconciliation).reconcileAll(50);
        assertTrue(requestIdDuringRun.get().startsWith("coins-reconciliation-"), "the run can be traced");
        assertNull(MDC.get("requestId"), "the requestId does not stick to the scheduler thread");
        assertEquals(1, registry.get("accounting.coins.reconciliation.runs").tag("result", "completed")
                .counter().count());
    }

    @Test
    @DisplayName("a failed run still clears the requestId of the thread")
    void clearsMdcOnFailure() {
        when(reconciliation.reconcileAll(50)).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, job::run);
        assertNull(MDC.get("requestId"));
        assertEquals(1, registry.get("accounting.coins.reconciliation.runs").tag("result", "failed")
                .counter().count());
    }

    @Test
    @DisplayName("an error recording the metrics does not count the run as failed too")
    void aMetricsErrorDoesNotCountTheRunTwice() {
        CoinsReconciliationMetrics brokenMetrics = mock(CoinsReconciliationMetrics.class);
        CoinsReconciliationRunSummary summary = new CoinsReconciliationRunSummary(1, 1, 0, 0, List.of(),
                Instant.now(), Instant.now());
        when(reconciliation.reconcileAll(50)).thenReturn(summary);
        doThrow(new IllegalStateException("registry down")).when(brokenMetrics).runCompleted(summary);

        assertThrows(IllegalStateException.class,
                () -> new CoinsReconciliationJob(reconciliation, brokenMetrics, 50).run());
        verify(brokenMetrics, never()).runFailed();
    }
}
