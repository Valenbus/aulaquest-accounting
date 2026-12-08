package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Plan 8, B27: the rows written apart (recordNow, and record in a read-only
 * transaction, after its commit) are not lost when every connection of the
 * main pool is taken by the transactions that audit. Each thread holds one
 * connection while it asks for the one of the row: with the row written on
 * the main pool, the pool is exhausted, the insert times out and the row is
 * lost. The main pool is shrunk to as many connections as threads.
 */
@TestPropertySource(properties = {
        "spring.datasource.hikari.maximum-pool-size=" + AuditEntryPoolExhaustionMySqlIntegrationTest.THREADS,
        "spring.datasource.hikari.connection-timeout=500"
})
class AuditEntryPoolExhaustionMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    /** Threads auditing at once, and connections of the main pool. */
    static final int THREADS = 2;

    private final String reference = "audit-pool-it-" + UUID.randomUUID();

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM audit_entries_audit WHERE reference LIKE ?", reference + "%");
        jdbc.update("DELETE FROM audit_entries WHERE reference LIKE ?", reference + "%");
    }

    @Test
    @DisplayName("Consultas auditadas que toman todo el pool no pierden su fila de auditoria")
    void readOnlyQueriesThatTakeThePoolKeepTheirRows() throws Exception {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        runConcurrently(barrier -> readOnly.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT 1", Integer.class);
            auditLogger.record(line("INVENTORY_VIEWED"));
            await(barrier);
        }));

        assertThat(rows()).isEqualTo(THREADS);
    }

    @Test
    @DisplayName("recordNow desde transacciones que toman todo el pool no pierde su fila")
    void recordNowFromTransactionsThatTakeThePoolKeepsTheRows() throws Exception {
        TransactionTemplate writable = new TransactionTemplate(transactionManager);

        runConcurrently(barrier -> writable.executeWithoutResult(status -> {
            jdbc.queryForObject("SELECT 1", Integer.class);
            await(barrier);
            auditLogger.recordNow(line("REVERSAL_BLOCKED"));
        }));

        assertThat(rows()).isEqualTo(THREADS);
    }

    private void runConcurrently(java.util.function.Consumer<CyclicBarrier> work) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(THREADS);
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<?>> runs = new ArrayList<>();
            for (int thread = 0; thread < THREADS; thread++) {
                runs.add(executor.submit(() -> work.accept(barrier)));
            }
            for (Future<?> run : runs) {
                run.get(30, TimeUnit.SECONDS);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static void await(CyclicBarrier barrier) {
        try {
            // Every thread holds its connection of the main pool from here on.
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception interrupted) {
            throw new IllegalStateException("The threads did not meet", interrupted);
        }
    }

    private AuditEvent line(String action) {
        return AuditEvent.of(action, AuditActor.system(), AuditResult.SUCCESS)
                .reference(reference + "-" + UUID.randomUUID())
                .build();
    }

    private int rows() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_entries WHERE reference LIKE ?", Integer.class,
                reference + "%");
    }
}
