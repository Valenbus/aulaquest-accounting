package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names and tags are the Grafana contract: change them on purpose. */
class CoinsReconciliationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinsReconciliationMetrics metrics = new CoinsReconciliationMetrics(registry);

    @Test
    @DisplayName("a completed run counts the run, each account result, the discrepancies and its duration")
    void countsACompletedRun() {
        Instant start = Instant.parse("2026-10-05T04:00:00Z");
        CoinsReconciliationRunSummary summary = new CoinsReconciliationRunSummary(10, 7, 2, 1,
                List.of(UUID.randomUUID()), start, start.plusSeconds(30));

        metrics.runCompleted(summary);

        assertEquals(1, registry.get("accounting.coins.reconciliation.runs").tag("result", "completed")
                .counter().count());
        assertEquals(7, registry.get("accounting.coins.reconciliation.accounts").tag("result", "consistent")
                .counter().count());
        assertEquals(1, registry.get("accounting.coins.reconciliation.accounts").tag("result", "inconclusive")
                .counter().count());
        assertEquals(2, registry.get("accounting.coins.reconciliation.discrepancies").counter().count());
        assertEquals(30, registry.get("accounting.coins.reconciliation.duration").timer().totalTime(TimeUnit.SECONDS));
        assertTrue(registry.get("accounting.coins.reconciliation.last.run").gauge().value() > 0);
    }

    @Test
    @DisplayName("every counter exists at 0 before the first run, so increase() sees the first discrepancies")
    void registersEverySeriesAtZero() {
        assertEquals(0, registry.get("accounting.coins.reconciliation.runs").tag("result", "completed")
                .counter().count());
        assertEquals(0, registry.get("accounting.coins.reconciliation.runs").tag("result", "failed")
                .counter().count());
        assertEquals(0, registry.get("accounting.coins.reconciliation.accounts").tag("result", "consistent")
                .counter().count());
        assertEquals(0, registry.get("accounting.coins.reconciliation.accounts").tag("result", "inconclusive")
                .counter().count());
        assertEquals(0, registry.get("accounting.coins.reconciliation.discrepancies").counter().count());
        assertEquals(2, registry.get("accounting.coins.reconciliation.runs").counters().size());
        assertEquals(2, registry.get("accounting.coins.reconciliation.accounts").counters().size());
    }

    @Test
    @DisplayName("a failed run counts as failed and still moves the last-run gauge")
    void countsAFailedRun() {
        metrics.runFailed();

        assertEquals(1, registry.get("accounting.coins.reconciliation.runs").tag("result", "failed")
                .counter().count());
        assertTrue(registry.get("accounting.coins.reconciliation.last.run").gauge().value() > 0);
    }
}
