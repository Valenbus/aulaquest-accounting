package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** El job programado solo delega en la conciliacion y marca sus lineas de log. */
class LivesReconciliationJobTest {

    private final LivesReconciliationService reconciliation = mock(LivesReconciliationService.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LivesReconciliationMetrics metrics = new LivesReconciliationMetrics(registry);
    private final LivesReconciliationJob job = jobWithBatch(50);

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("Recorre todas las cuentas con el lote configurado y devuelve el resumen")
    void delegatesWithConfiguredBatchSize() {
        LivesReconciliationRunSummary summary = new LivesReconciliationRunSummary(3, 2, 1, 0, List.of(),
                Instant.now(), Instant.now());
        AtomicReference<String> requestIdDuringRun = new AtomicReference<>();
        when(reconciliation.reconcileAll(50)).thenAnswer(invocation -> {
            requestIdDuringRun.set(MDC.get("requestId"));
            return summary;
        });

        assertSame(summary, job.run());
        verify(reconciliation).reconcileAll(50);
        assertTrue(requestIdDuringRun.get().startsWith("lives-reconciliation-"), "la corrida se puede rastrear");
        assertNull(MDC.get("requestId"), "no deja el requestId pegado al hilo del scheduler");
        assertEquals(1, count(LivesReconciliationMetrics.RUNS, "result", "completed"), "una corrida completa");
        assertEquals(0, count(LivesReconciliationMetrics.RUNS, "result", "failed"));
        assertEquals(2, count(LivesReconciliationMetrics.ACCOUNTS, "result", "consistent"));
        assertEquals(1, count(LivesReconciliationMetrics.ACCOUNTS, "result", "discrepancy"));
        assertTrue(registry.get(LivesReconciliationMetrics.LAST_RUN).gauge().value() > 0, "ultima corrida");
    }

    @Test
    @DisplayName("Un lote fuera de 1..500 impide crear el job, sin esperar a la corrida nocturna")
    void rejectsBatchSizeOutOfRange() {
        assertThrows(IllegalArgumentException.class, () -> jobWithBatch(0), "0");
        assertThrows(IllegalArgumentException.class, () -> jobWithBatch(501), "501");
        assertSame(LivesReconciliationJob.class, jobWithBatch(1).getClass(), "1");
        assertSame(LivesReconciliationJob.class, jobWithBatch(500).getClass(), "500");
    }

    @Test
    @DisplayName("Si la corrida falla, igual limpia el requestId del hilo")
    void clearsMdcOnFailure() {
        when(reconciliation.reconcileAll(50)).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, job::run);
        assertNull(MDC.get("requestId"));
        assertEquals(1, count(LivesReconciliationMetrics.RUNS, "result", "failed"), "la corrida fallida cuenta");
        assertEquals(0, count(LivesReconciliationMetrics.RUNS, "result", "completed"));
    }

    private LivesReconciliationJob jobWithBatch(int batchSize) {
        return new LivesReconciliationJob(reconciliation, metrics, batchSize);
    }

    private double count(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).counter().count();
    }
}
