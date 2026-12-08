package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.ReservedSnapshot;
import ar.edu.utn.frc.tup.p4.repositories.accounts.ReservedReconciliationRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.accounts.ReservedReconciliationJob;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The reserved diagnostic only reports: CRITICAL line and metric per account, never a write (#511, OBS-02). */
class ReservedReconciliationJobTest {

    private static final String DISCREPANCIES = ReservedReconciliationMetrics.DISCREPANCIES;

    private final ReservedReconciliationRepository repository = mock(ReservedReconciliationRepository.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ReservedReconciliationJob job = job(500);

    @Test
    @DisplayName("a coin account can fail both checks: it leaves one line and one count per reason")
    void reportsEveryReasonOfACoinAccount() {
        when(repository.findCoinDiscrepancies(anyInt())).thenReturn(List.of(
                coins("acc-1", "50.00", "0.00", "20.00"),
                coins("acc-2", "10.00", "30.00", "100.00")));
        when(repository.findLifeDiscrepancies(anyInt())).thenReturn(List.of(lives("acc-3", 2, 1)));

        try (LogCapture log = LogCapture.start(ReservedReconciliationJob.class, Level.WARN)) {
            assertEquals(3, job.run());

            List<String> lines = log.messages();
            assertEquals(4, lines.size(), String.join("\n", lines));
            // A broken invariant: ERROR with the CRITICAL prefix, counted by accounting.logs.critical.
            assertTrue(lines.get(0).startsWith("CRITICAL: RESERVED_RECONCILIATION_DISCREPANCY domain=coinholds "
                    + "reason=pending_mismatch organization=org-1 account=acc-1"), lines.get(0));
            assertTrue(log.lines(Level.ERROR).size() == 4, "every discrepancy is an ERROR");
            assertTrue(lines.get(1).contains("reason=reserved_above_total organization=org-1 account=acc-1"), lines.get(1));
            assertTrue(lines.get(2).contains("reason=pending_mismatch organization=org-1 account=acc-2"), lines.get(2));
            assertTrue(lines.get(3).contains("domain=lifeholds reason=pending_mismatch organization=org-1 account=acc-3"), lines.get(3));
        }
        assertEquals(2, discrepancies("coinholds", "pending_mismatch"));
        assertEquals(1, discrepancies("coinholds", "reserved_above_total"));
        assertEquals(1, discrepancies("lifeholds", "pending_mismatch"));
        assertEquals(1, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "completed").counter().count());
    }

    @Test
    @DisplayName("with nothing to report the run completes without a WARN")
    void aCleanRunLeavesNoWarning() {
        when(repository.findCoinDiscrepancies(anyInt())).thenReturn(List.of());
        when(repository.findLifeDiscrepancies(anyInt())).thenReturn(List.of());

        try (LogCapture log = LogCapture.start(ReservedReconciliationJob.class, Level.WARN)) {
            assertEquals(0, job.run());
            assertTrue(log.messages().isEmpty());
        }
        assertEquals(1, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "completed").counter().count());
    }

    @Test
    @DisplayName("more accounts than the limit: the first ones are listed and the cut is said once")
    void cutsTheListAtTheLimit() {
        ReservedReconciliationJob small = job(1);
        when(repository.findCoinDiscrepancies(2)).thenReturn(List.of(
                coins("acc-1", "5.00", "0.00", "100.00"), coins("acc-2", "5.00", "0.00", "100.00")));
        when(repository.findLifeDiscrepancies(2)).thenReturn(List.of());

        try (LogCapture log = LogCapture.start(ReservedReconciliationJob.class, Level.WARN)) {
            assertEquals(1, small.run());
            assertTrue(log.messages().get(0).startsWith("RESERVED_RECONCILIATION_TRUNCATED domain=coinholds"));
            assertTrue(log.lines(Level.WARN).stream().anyMatch(line -> line.message()
                    .startsWith("RESERVED_RECONCILIATION_TRUNCATED")), "the cut is a WARN");
            assertEquals(2, log.messages().size());
        }
        verify(repository).findCoinDiscrepancies(2);
        assertEquals(1, discrepancies("coinholds", "pending_mismatch"));
        assertEquals(1, truncated("coinholds"));
        assertEquals(0, truncated("lifeholds"));
    }

    @Test
    @DisplayName("a read failure counts the run as failed and propagates")
    void aFailureCountsAsFailed() {
        when(repository.findCoinDiscrepancies(anyInt())).thenThrow(new IllegalStateException("database down"));

        assertThrows(IllegalStateException.class, job::run);
        assertEquals(1, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "failed").counter().count());
        assertEquals(0, registry.get(ReservedReconciliationMetrics.RUNS).tag("result", "completed").counter().count());
    }

    @Test
    @DisplayName("the limit has to be at least one")
    void rejectsAnEmptyLimit() {
        assertThrows(IllegalArgumentException.class, () -> job(0));
    }

    private ReservedReconciliationJob job(int maxReported) {
        return new ReservedReconciliationJob(repository, new ReservedReconciliationMetrics(registry),
                mock(PlatformTransactionManager.class), maxReported);
    }

    private double discrepancies(String domain, String reason) {
        return registry.get(DISCREPANCIES).tag("domain", domain).tag("reason", reason).counter().count();
    }

    private double truncated(String domain) {
        return registry.get(ReservedReconciliationMetrics.TRUNCATED).tag("domain", domain).counter().count();
    }

    private static ReservedSnapshot coins(String account, String reserved, String pending, String total) {
        return new ReservedSnapshot(account, "org-1", "stu", "crs", new BigDecimal(reserved), new BigDecimal(pending),
                new BigDecimal(total));
    }

    private static ReservedSnapshot lives(String account, int reserved, int pending) {
        return new ReservedSnapshot(account, "org-1", "stu", "crs", BigDecimal.valueOf(reserved), BigDecimal.valueOf(pending),
                BigDecimal.valueOf(3));
    }
}
