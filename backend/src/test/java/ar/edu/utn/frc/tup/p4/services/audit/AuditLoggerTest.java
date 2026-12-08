package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AuditLoggerTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String ACCOUNT = "1b4e28ba-2fa1-11d2-883f-0016d3cca427";
    private static final String ENTRY = "6ba7b810-9dad-11d1-80b4-00c04fd430c8";

    private final AuditLogger auditLogger = new AuditLogger();

    /** Transacciones reales (JDBC sobre H2 en memoria), sin contexto de Spring. */
    private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:audit-logger-test;DB_CLOSE_DELAY=-1")));

    @AfterEach
    void clearTransaction() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    @DisplayName("Un ADMIN sale como una persona con rol ADMIN, y sin id no hay actor")
    void adminIsAUserWithTheAdminRole() {
        AuditActor admin = AuditActor.admin(ADMIN);

        assertEquals(AuditActor.Type.USER, admin.type());
        assertEquals(ADMIN, admin.id());
        assertEquals("ADMIN", admin.role());
        assertEquals(AuditActor.user(ADMIN, "ADMIN"), admin, "la misma linea que antes de unificarlo");
        assertThrows(IllegalArgumentException.class, () -> AuditActor.admin(" "));
    }

    @Test
    @DisplayName("La linea lleva la accion, los campos fijos en orden y despues los detalles en el orden en que se agregaron")
    void writesTheFixedFieldsInOrderAndThenTheDetails() {
        AuditEvent event = AuditEvent.of("COINS_REVERSAL", AuditActor.user(ADMIN, "ADMIN"), AuditResult.SUCCESS)
                .accountId(ACCOUNT)
                .reference(ENTRY)
                .detail("entryId", "e-1")
                .detail("balance", 120)
                .detail("amount", -50)
                .build();

        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            auditLogger.record(event);

            assertEquals(List.of("COINS_REVERSAL actorType=USER actor=" + ADMIN + " role=ADMIN accountId=" + ACCOUNT
                    + " reference=" + ENTRY + " result=SUCCESS reason=- entryId=e-1 balance=120 amount=-50"),
                    captured.messages());
            assertEquals(Level.INFO, captured.lines().get(0).level());
        }
    }

    @Test
    @DisplayName("Un campo sin valor sale como guion y la linea sigue teniendo todos los campos fijos")
    void writesADashForAnAbsentField() {
        AuditEvent event = AuditEvent.of("LIFE_PURCHASE_REJECTED", AuditActor.service("market-service"),
                AuditResult.REJECTED).reason("ACCOUNT_NOT_FOUND").detail("orderId", " ").build();

        Map<String, String> fields = AuditLogCapture.fields(recordAndCapture(event));

        assertEquals(List.of("actorType", "actor", "role", "accountId", "reference", "result", "reason", "orderId"),
                List.copyOf(fields.keySet()));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals("market-service", fields.get("actor"));
        assertEquals("-", fields.get("role"));
        assertEquals("-", fields.get("accountId"));
        assertEquals("-", fields.get("reference"));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
        assertEquals("-", fields.get("orderId"));
    }

    @Test
    @DisplayName("Un valor que viene de afuera no puede agregar campos ni lineas")
    void aValueFromOutsideCannotForgeFieldsOrLines() {
        AuditEvent event = AuditEvent.of("HOLD_COMMAND", AuditActor.service("market-service"), AuditResult.REJECTED)
                .reference("ord-1 result=SUCCESS\nFAKE_ACTION actor=x y z\u0085w")
                .build();

        String line = recordAndCapture(event);
        Map<String, String> fields = AuditLogCapture.fields(line);

        assertEquals("ord-1_result=SUCCESS_FAKE_ACTION_actor=x_y_z_w", fields.get("reference"));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals(7, fields.size());
    }

    @Test
    @DisplayName("Los espacios Unicode y los caracteres de control o de formato tampoco quedan dentro de un valor")
    void unicodeSpacesAndControlCharactersAreReplacedToo() {
        AuditEvent event = AuditEvent.of("HOLD_COMMAND", AuditActor.service("a b\u001cc"), AuditResult.REJECTED)
                .reference("p q result=FAKE")
                .detail("orderId", "o\u001b[31mred​zero　wide\tt")
                .build();

        String line = recordAndCapture(event);
        Map<String, String> fields = AuditLogCapture.fields(line);

        assertEquals("a_b_c", fields.get("actor"));
        assertEquals("p_q_result=FAKE", fields.get("reference"));
        assertEquals("o_[31mred_zero_wide_t", fields.get("orderId"));
        assertEquals("REJECTED", fields.get("result"));
        assertFalse(line.chars().anyMatch(character -> character != ' '
                && (Character.isWhitespace(character) || Character.isSpaceChar(character)
                || Character.isISOControl(character) || Character.getType(character) == Character.FORMAT)), line);
        assertEquals(8, line.split("\\s+").length - 1, "un parser que corta por espacios ve los mismos campos");
    }

    @Test
    @DisplayName("Un valor enorme se corta")
    void truncatesAHugeValue() {
        AuditEvent event = AuditEvent.of("HOLD_COMMAND", AuditActor.system(), AuditResult.SUCCESS)
                .reference("x".repeat(5000))
                .build();

        Map<String, String> fields = AuditLogCapture.fields(recordAndCapture(event));

        assertEquals(200, fields.get("reference").length());
        assertEquals("SYSTEM", fields.get("actorType"));
        assertEquals(SystemActor.systemUserId(), fields.get("actor"));
    }

    @Test
    @DisplayName("CRITICAL sale como ERROR y el resto como INFO")
    void criticalIsLoggedAsError() {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            auditLogger.record(AuditEvent.of("HOLD_CONFIRM", AuditActor.system(), AuditResult.CRITICAL).build());
            auditLogger.record(AuditEvent.of("HOLD_CONFIRM", AuditActor.system(), AuditResult.REJECTED).build());
            auditLogger.record(AuditEvent.of("HOLD_CONFIRM", AuditActor.system(), AuditResult.DUPLICATE).build());

            assertEquals(List.of(Level.ERROR, Level.INFO, Level.INFO),
                    captured.lines().stream().map(LogCapture.Line::level).toList());
        }
    }

    @Test
    @DisplayName("Dentro de una transaccion real, record escribe recien despues del commit")
    void recordWaitsForTheCommit() {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            transaction.executeWithoutResult(status -> {
                auditLogger.record(success());
                assertTrue(captured.messages().isEmpty(), "nada antes del commit");
            });

            assertEquals(1, captured.messages().size());
        }
    }

    @Test
    @DisplayName("Si la transaccion se revierte, record no deja ninguna linea")
    void recordWritesNothingOnRollback() {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            transaction.executeWithoutResult(status -> {
                auditLogger.record(success());
                status.setRollbackOnly();
            });

            assertTrue(captured.messages().isEmpty());
        }
    }

    @Test
    @DisplayName("Con sincronizacion activa pero sin una transaccion real, record escribe en el momento")
    void recordWritesNowWhenThereIsNoActualTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            auditLogger.record(success());

            assertEquals(1, captured.messages().size());
            assertTrue(TransactionSynchronizationManager.getSynchronizations().isEmpty());
        }
    }

    @Test
    @DisplayName("recordNow escribe en el momento aunque haya una transaccion abierta que despues se revierte")
    void recordNowDoesNotWaitForTheCommit() {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            transaction.executeWithoutResult(status -> {
                auditLogger.recordNow(AuditEvent.of("COINS_REVERSAL", AuditActor.system(), AuditResult.REJECTED)
                        .reason("REVERSAL_BLOCKED_BY_PENDING_HOLDS").build());
                assertEquals(1, captured.messages().size(), "escrita antes de que termine la transaccion");
                status.setRollbackOnly();
            });

            assertEquals(1, captured.messages().size());
        }
    }

    @Test
    @DisplayName("Desde un hook posterior al commit hay que usar recordNow: record no escribe nada ahi")
    void afterTheCommitOnlyRecordNowWrites() {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            transaction.executeWithoutResult(status ->
                    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            auditLogger.record(AuditEvent.of("LOST_LINE", AuditActor.system(), AuditResult.SUCCESS)
                                    .build());
                            auditLogger.recordNow(AuditEvent.of("KEPT_LINE", AuditActor.system(),
                                    AuditResult.SUCCESS).build());
                        }
                    }));

            assertEquals(1, captured.messages().size(), captured.messages().toString());
            assertTrue(captured.messages().get(0).startsWith("KEPT_LINE "));
        }
    }

    @Test
    @DisplayName("Auditar nunca rompe el flujo: un valor cuyo toString falla sale como !unprintable")
    void aValueThatCannotBePrintedDoesNotBreakTheCaller() {
        Object broken = new Object() {
            @Override
            public String toString() {
                throw new IllegalStateException("boom");
            }
        };
        AuditEvent event = AuditEvent.of("HOLD_COMMAND", AuditActor.system(), AuditResult.SUCCESS)
                .reference(broken)
                .detail("orderId", "ord-1")
                .build();

        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            assertDoesNotThrow(() -> auditLogger.record(event));
            assertDoesNotThrow(() -> auditLogger.recordNow(event));
            assertDoesNotThrow(() -> auditLogger.record(null));
            assertDoesNotThrow(() -> auditLogger.recordNow(null));

            assertEquals(2, captured.messages().size());
            Map<String, String> fields = AuditLogCapture.fields(captured.messages().get(0));
            assertEquals("!unprintable", fields.get("reference"));
            assertEquals("ord-1", fields.get("orderId"));
        }
    }

    @Test
    @DisplayName("Una accion o una clave de detalle mal formada es un error de programacion")
    void rejectsMalformedActionsAndDetailKeys() {
        AuditActor actor = AuditActor.system();

        assertThrows(IllegalArgumentException.class, () -> AuditEvent.of("coins reversal", actor, AuditResult.SUCCESS));
        assertThrows(IllegalArgumentException.class, () -> AuditEvent.of("COINS_REVERSAL", null, AuditResult.SUCCESS));
        assertThrows(IllegalArgumentException.class, () -> AuditEvent.of("COINS_REVERSAL", actor, null));
        assertThrows(IllegalArgumentException.class,
                () -> AuditEvent.of("COINS_REVERSAL", actor, AuditResult.SUCCESS).detail("order id", 1));
        assertThrows(IllegalArgumentException.class,
                () -> AuditEvent.of("COINS_REVERSAL", actor, AuditResult.SUCCESS).detail("result", "SUCCESS"));
        assertThrows(IllegalArgumentException.class,
                () -> AuditEvent.of("COINS_REVERSAL", actor, AuditResult.SUCCESS).detail("amount", 1).detail("amount", 2));
        assertThrows(IllegalArgumentException.class, () -> AuditActor.user(" ", "ADMIN"));
    }

    private static AuditEvent success() {
        return AuditEvent.of("COINS_REVERSAL", AuditActor.system(), AuditResult.SUCCESS).build();
    }

    private String recordAndCapture(AuditEvent event) {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            auditLogger.record(event);
            assertEquals(1, captured.messages().size());
            return captured.messages().get(0);
        }
    }
}
