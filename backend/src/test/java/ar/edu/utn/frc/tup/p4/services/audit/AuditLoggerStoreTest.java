package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * En que transaccion guarda AuditLogger cada linea en el AuditEntryStore. El
 * store es un doble que anota cada llamada; que la fila de verdad se revierta
 * o quede lo prueba JdbcAuditEntryStoreMySqlIntegrationTest contra MySQL.
 */
class AuditLoggerStoreTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String ACCOUNT = "1b4e28ba-2fa1-11d2-883f-0016d3cca427";

    private final RecordingStore store = new RecordingStore();
    private final AuditLogger auditLogger = new AuditLogger(store);

    /** Transacciones reales (JDBC sobre H2 en memoria), sin contexto de Spring. */
    private final DataSourceTransactionManager transactionManager = new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:audit-logger-store-test;DB_CLOSE_DELAY=-1"));

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    @DisplayName("La fila lleva los mismos valores limpios que la linea, null donde la linea dice guion, y la traza del MDC")
    void theRowCarriesTheSameValuesAsTheLine() {
        MDC.put("traceId", "4bf92f3577b34da6a3ce929d0e0e4736");
        MDC.put("requestId", "req-1");
        AuditEvent event = AuditEvent.of("COINS_REVERSAL", AuditActor.admin(ADMIN), AuditResult.SUCCESS)
                .accountId(ACCOUNT)
                .detail("note", "a b\nc")
                .detail("missing", null)
                .build();

        auditLogger.record(event);

        AuditEntry entry = store.only("apart");
        assertEquals("COINS_REVERSAL", entry.action());
        assertEquals(AuditActor.Type.USER, entry.actorType());
        assertEquals(ADMIN, entry.actor());
        assertEquals("ADMIN", entry.role());
        assertEquals(ACCOUNT, entry.accountId());
        assertNull(entry.reference());
        assertNull(entry.reason());
        assertEquals("a_b_c", entry.details().get("note"));
        assertTrue(entry.details().containsKey("missing"));
        assertNull(entry.details().get("missing"));
        assertEquals("4bf92f3577b34da6a3ce929d0e0e4736", entry.traceId());
        assertEquals("req-1", entry.requestId());
    }

    @Test
    @DisplayName("record en una transaccion de escritura guarda en esa misma transaccion, antes del commit")
    void recordStoresInsideAWritableTransaction() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            auditLogger.record(success());
            assertEquals(List.of("current"), store.calls, "ya guardada, dentro de la transaccion");
        });

        assertEquals(List.of("current"), store.calls);
    }

    @Test
    @DisplayName("record en una transaccion de solo lectura guarda recien despues del commit, en una transaccion propia")
    void recordStoresAfterTheCommitOfAReadOnlyTransaction() {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        readOnly.executeWithoutResult(status -> {
            auditLogger.record(success());
            assertTrue(store.calls.isEmpty(), "MySQL no deja insertar en una transaccion READ ONLY");
        });

        assertEquals(List.of("apart"), store.calls);
    }

    @Test
    @DisplayName("Si la transaccion de solo lectura se revierte, record no guarda nada, igual que no escribe la linea")
    void recordStoresNothingWhenAReadOnlyTransactionRollsBack() {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        readOnly.executeWithoutResult(status -> {
            auditLogger.record(success());
            status.setRollbackOnly();
        });

        assertTrue(store.calls.isEmpty());
    }

    @Test
    @DisplayName("Sin transaccion, record guarda en una transaccion propia")
    void recordStoresApartWithoutATransaction() {
        auditLogger.record(success());

        assertEquals(List.of("apart"), store.calls);
    }

    @Test
    @DisplayName("recordNow guarda siempre en una transaccion propia, aunque haya una abierta")
    void recordNowAlwaysStoresApart() {
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            auditLogger.recordNow(success());
            status.setRollbackOnly();
        });

        assertEquals(List.of("apart"), store.calls);
    }

    @Test
    @DisplayName("Si la fila no se puede guardar, la linea sale igual, queda un ERROR tecnico y el llamador no se entera")
    void aStoreFailureDoesNotBreakTheCaller() {
        store.failing = true;

        try (LogCapture audit = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO);
             LogCapture technical = LogCapture.start(AuditLogger.class, Level.ERROR)) {
            assertDoesNotThrow(() -> new TransactionTemplate(transactionManager)
                    .executeWithoutResult(status -> auditLogger.record(success())));
            assertDoesNotThrow(() -> auditLogger.recordNow(success()));

            assertEquals(2, audit.messages().size());
            assertEquals(2, technical.lines(Level.ERROR).size());
            assertTrue(technical.messages().get(0).contains("COINS_REVERSAL"));
        }
    }

    @Test
    @DisplayName("Un deadlock al guardar dentro de la transaccion del llamador se propaga: InnoDB ya la revirtio (#516)")
    void aLostDeadlockInsideTheCallerTransactionReachesTheCaller() {
        CannotAcquireLockException deadlock = new CannotAcquireLockException("insert failed",
                new SQLException("Deadlock found when trying to get lock", "40001", 1213));
        store.failure = deadlock;

        try (LogCapture technical = LogCapture.start(AuditLogger.class, Level.ERROR)) {
            RuntimeException thrown = assertThrows(RuntimeException.class, () -> new TransactionTemplate(
                    transactionManager).executeWithoutResult(status -> auditLogger.record(success())));

            assertSame(deadlock, thrown, "the caller sees the original failure and rolls back");
            assertEquals(1, technical.lines(Level.ERROR).size());
        }
    }

    @Test
    @DisplayName("Un deadlock fuera de la transaccion del llamador (recordNow, sin transaccion) no le llega")
    void aLostDeadlockApartDoesNotReachTheCaller() {
        store.failure = new CannotAcquireLockException("insert failed",
                new SQLException("Deadlock found when trying to get lock", "40001", 1213));

        assertDoesNotThrow(() -> auditLogger.recordNow(success()));
        assertDoesNotThrow(() -> auditLogger.record(success()));
    }

    @Test
    @DisplayName("Un timeout de lock solo revierte la sentencia: se sigue tragando")
    void aLockWaitTimeoutInsideTheCallerTransactionIsStillSwallowed() {
        store.failure = new CannotAcquireLockException("insert failed",
                new SQLException("Lock wait timeout exceeded", "HY000", 1205));

        assertDoesNotThrow(() -> new TransactionTemplate(transactionManager)
                .executeWithoutResult(status -> auditLogger.record(success())));
    }

    @Test
    @DisplayName("Sin store (los tests sin base, o el flag apagado) la auditoria sale solo por el log")
    void withoutAStoreOnlyTheLogIsWritten() {
        try (LogCapture audit = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            new AuditLogger().record(success());

            assertEquals(1, audit.messages().size());
        }
    }

    private static AuditEvent success() {
        return AuditEvent.of("COINS_REVERSAL", AuditActor.system(), AuditResult.SUCCESS).build();
    }

    /** Anota en que forma se guardo cada linea: "current" (insert) o "apart" (insertApart). */
    private static final class RecordingStore implements AuditEntryStore {

        private final List<String> calls = new ArrayList<>();
        private final List<AuditEntry> entries = new ArrayList<>();
        private boolean failing;
        private RuntimeException failure;

        @Override
        public void insert(AuditEntry entry) {
            keep("current", entry);
        }

        @Override
        public void insertApart(AuditEntry entry) {
            keep("apart", entry);
        }

        private void keep(String how, AuditEntry entry) {
            if (failing) {
                throw new IllegalStateException("store down");
            }
            if (failure != null) {
                throw failure;
            }
            calls.add(how);
            entries.add(entry);
        }

        private AuditEntry only(String how) {
            assertEquals(List.of(how), calls);
            return entries.get(0);
        }
    }
}
