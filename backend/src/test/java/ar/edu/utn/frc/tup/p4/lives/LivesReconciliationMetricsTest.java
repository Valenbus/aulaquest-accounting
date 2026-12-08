package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nombres y tags de accounting.lives.reconciliation.*: son el contrato con el
 * tablero de Grafana, asi que un cambio aca tiene que ser a proposito.
 */
class LivesReconciliationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final LivesReconciliationMetrics metrics = new LivesReconciliationMetrics(registry);

    @Test
    @DisplayName("Todas las series existen en 0 desde el arranque, para que increase() vea el primer evento")
    void registersEverySeriesAtStartup() {
        assertEquals(0, count(LivesReconciliationMetrics.RUNS, "result", "completed"));
        assertEquals(0, count(LivesReconciliationMetrics.RUNS, "result", "failed"));
        assertEquals(0, count(LivesReconciliationMetrics.ACCOUNTS, "result", "consistent"));
        assertEquals(0, count(LivesReconciliationMetrics.ACCOUNTS, "result", "discrepancy"));
        assertEquals(0, count(LivesReconciliationMetrics.ACCOUNTS, "result", "inconclusive"));
        assertEquals(0, count(LivesReconciliationMetrics.DISCREPANCIES, "result", "discrepancy"));
        assertEquals(0, count(LivesReconciliationMetrics.DISCREPANCIES, "result", "inconclusive"));
        assertEquals(0, registry.get(LivesReconciliationMetrics.LAST_RUN).gauge().value(), "sin corridas");
    }

    @Test
    @DisplayName("Cada alerta suma por su estado; una cuenta consistente no es una alerta")
    void countsAlertsByStatus() {
        metrics.alert(LivesReconciliationStatus.DISCREPANCY);
        metrics.alert(LivesReconciliationStatus.DISCREPANCY);
        metrics.alert(LivesReconciliationStatus.INCONCLUSIVE);

        assertEquals(2, count(LivesReconciliationMetrics.DISCREPANCIES, "result", "discrepancy"));
        assertEquals(1, count(LivesReconciliationMetrics.DISCREPANCIES, "result", "inconclusive"));
        assertThrows(IllegalArgumentException.class, () -> metrics.alert(LivesReconciliationStatus.CONSISTENT));
    }

    @Test
    @DisplayName("Una corrida completa cuenta la corrida, sus cuentas, su duracion y la hora")
    void recordsACompletedRun() {
        Instant startedAt = Instant.parse("2026-10-07T04:30:00Z");
        metrics.runCompleted(new LivesReconciliationRunSummary(6, 3, 2, 1, List.of(), startedAt,
                startedAt.plus(Duration.ofSeconds(12))));

        assertEquals(1, count(LivesReconciliationMetrics.RUNS, "result", "completed"));
        assertEquals(3, count(LivesReconciliationMetrics.ACCOUNTS, "result", "consistent"));
        assertEquals(2, count(LivesReconciliationMetrics.ACCOUNTS, "result", "discrepancy"));
        assertEquals(1, count(LivesReconciliationMetrics.ACCOUNTS, "result", "inconclusive"));
        assertEquals(12, registry.get(LivesReconciliationMetrics.DURATION).timer().totalTime(TimeUnit.SECONDS),
                0.001);
        assertTrue(registry.get(LivesReconciliationMetrics.LAST_RUN).gauge().value() > 0);
        assertEquals(0, count(LivesReconciliationMetrics.DISCREPANCIES, "result", "discrepancy"),
                "las alertas las cuenta el servicio, no el resumen: no se cuentan dos veces");
    }

    @Test
    @DisplayName("Una corrida fallida cuenta como failed y actualiza la hora")
    void recordsAFailedRun() {
        metrics.runFailed();

        assertEquals(1, count(LivesReconciliationMetrics.RUNS, "result", "failed"));
        assertEquals(0, count(LivesReconciliationMetrics.RUNS, "result", "completed"));
        assertTrue(registry.get(LivesReconciliationMetrics.LAST_RUN).gauge().value() > 0);
    }

    private double count(String name, String tag, String value) {
        return registry.get(name).tag(tag, value).counter().count();
    }
}
