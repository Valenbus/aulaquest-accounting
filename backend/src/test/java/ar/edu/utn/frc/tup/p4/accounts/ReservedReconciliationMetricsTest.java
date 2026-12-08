package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics.HoldDomain;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics.Reason;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names and tags are the Grafana contract: change them on purpose (#511, OBS-02). */
class ReservedReconciliationMetricsTest {

    private static final String DISCREPANCIES = "accounting.accounts.reserved.reconciliation.discrepancies";

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ReservedReconciliationMetrics metrics = new ReservedReconciliationMetrics(registry);

    @Test
    @DisplayName("every valid series exists at 0 before the first run")
    void registersEverySeriesAtZero() {
        assertEquals("accounting.accounts.reserved.reconciliation.runs", ReservedReconciliationMetrics.RUNS);
        assertEquals(DISCREPANCIES, ReservedReconciliationMetrics.DISCREPANCIES);
        assertEquals(0, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "completed").counter().count());
        assertEquals(0, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "failed").counter().count());
        assertEquals(0, discrepancies("coinholds", "pending_mismatch"));
        assertEquals(0, discrepancies("coinholds", "reserved_above_total"));
        assertEquals(0, discrepancies("lifeholds", "pending_mismatch"));
        assertEquals(3, registry.get(DISCREPANCIES).counters().size(), "lives have no reserved-above-total series");
        assertEquals(0, registry.get(ReservedReconciliationMetrics.LAST_RUN).gauge().value());
        assertEquals("accounting.accounts.reserved.reconciliation.truncated", ReservedReconciliationMetrics.TRUNCATED);
        assertEquals(0, registry.get(ReservedReconciliationMetrics.TRUNCATED).tag("domain", "coinholds").counter()
                .count());
        assertEquals(0, registry.get(ReservedReconciliationMetrics.TRUNCATED).tag("domain", "lifeholds").counter()
                .count());
    }

    @Test
    @DisplayName("a cut list counts by kind of hold")
    void countsACutList() {
        metrics.listCut(HoldDomain.LIFEHOLDS);

        assertEquals(1, registry.get(ReservedReconciliationMetrics.TRUNCATED).tag("domain", "lifeholds").counter()
                .count());
        assertEquals(0, registry.get(ReservedReconciliationMetrics.TRUNCATED).tag("domain", "coinholds").counter()
                .count());
    }

    @Test
    @DisplayName("a discrepancy counts by kind of hold and reason, with only those two tags")
    void countsADiscrepancy() {
        metrics.discrepancy(HoldDomain.COINHOLDS, Reason.RESERVED_ABOVE_TOTAL);
        metrics.discrepancy(HoldDomain.LIFEHOLDS, Reason.PENDING_MISMATCH);
        metrics.discrepancy(HoldDomain.LIFEHOLDS, Reason.PENDING_MISMATCH);

        assertEquals(1, discrepancies("coinholds", "reserved_above_total"));
        assertEquals(2, discrepancies("lifeholds", "pending_mismatch"));
        assertEquals(2, registry.get(DISCREPANCIES).tag("domain", "lifeholds").counter().getId().getTags().size());
    }

    @Test
    @DisplayName("lives have no reserved-above-total check")
    void rejectsAnImpossibleSeries() {
        assertThrows(IllegalArgumentException.class,
                () -> metrics.discrepancy(HoldDomain.LIFEHOLDS, Reason.RESERVED_ABOVE_TOTAL));
    }

    @Test
    @DisplayName("each run counts by result and moves the last-run gauge")
    void countsRuns() {
        metrics.runCompleted();
        metrics.runFailed();

        assertEquals(1, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "completed").counter().count());
        assertEquals(1, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "failed").counter().count());
        assertTrue(registry.get(ReservedReconciliationMetrics.LAST_RUN).gauge().value() > 0);
    }

    private double discrepancies(String domain, String reason) {
        return registry.get(DISCREPANCIES).tag("domain", domain).tag("reason", reason).counter().count();
    }
}
