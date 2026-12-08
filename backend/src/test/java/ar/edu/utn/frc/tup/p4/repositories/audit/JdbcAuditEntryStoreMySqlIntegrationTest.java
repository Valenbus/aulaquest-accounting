package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/**
 * Las lineas de AuditLogger guardadas en audit_entries contra MySQL real: que
 * la fila se revierta con la transaccion del llamador, que la de recordNow
 * quede, que una consulta de solo lectura tambien deje la suya y que una falla
 * al guardar no le revierta nada al llamador.
 */
class JdbcAuditEntryStoreMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    /** Marca las filas de cada test, para leerlas y borrarlas sin tocar las de otros. */
    private final String reference = "audit-it-" + UUID.randomUUID();

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @AfterEach
    void cleanUp() {
        MDC.clear();
        jdbc.update("DELETE FROM audit_entries_audit WHERE reference LIKE ?", reference + "%");
        jdbc.update("DELETE FROM audit_entries WHERE reference LIKE ?", reference + "%");
    }

    @Test
    @DisplayName("Una linea confirmada queda con todos sus campos, los detalles en JSON y su copia en audit_entries_audit")
    void aCommittedLineIsStoredWithAllItsFields() {
        String account = UUID.randomUUID().toString();
        MDC.put("requestId", "req-audit-it");

        // La traza se abre como en la app: el tracer es el dueno del traceId del MDC.
        try (TraceContext.Scope trace = TraceContext.open(TRACEPARENT)) {
            writable().executeWithoutResult(status -> auditLogger.record(
                    AuditEvent.of("COINS_REVERSAL", AuditActor.admin(ADMIN), AuditResult.SUCCESS)
                            .accountId(account)
                            .reference(reference)
                            .detail("amount", -50)
                            .detail("note", null)
                            .build()));
        }

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT action, actor_type, actor, actor_role, account_id, result, reason, "
                        + "JSON_UNQUOTE(JSON_EXTRACT(details, '$.amount')) AS amount, "
                        + "JSON_TYPE(JSON_EXTRACT(details, '$.note')) AS note_type, "
                        + "trace_id, request_id, created_user, last_updated_user, is_active "
                        + "FROM audit_entries WHERE reference = ?", reference);
        assertThat(row).containsEntry("action", "COINS_REVERSAL")
                .containsEntry("actor_type", "USER")
                .containsEntry("actor", ADMIN)
                .containsEntry("actor_role", "ADMIN")
                .containsEntry("account_id", account)
                .containsEntry("result", "SUCCESS")
                .containsEntry("amount", "-50")
                .containsEntry("note_type", "NULL")
                .containsEntry("trace_id", "4bf92f3577b34da6a3ce929d0e0e4736")
                .containsEntry("request_id", "req-audit-it")
                .containsEntry("created_user", ADMIN)
                .containsEntry("last_updated_user", ADMIN);
        assertThat(row.get("reason")).isNull();
        assertThat(count("audit_entries_audit")).isEqualTo(1);
    }

    @Test
    @DisplayName("Si la transaccion del llamador se revierte, la fila de record se revierte con ella")
    void recordIsRolledBackWithTheCaller() {
        writable().executeWithoutResult(status -> {
            auditLogger.record(line("COINS_REVERSAL", AuditActor.system()));
            status.setRollbackOnly();
        });

        assertThat(count("audit_entries")).isZero();
    }

    @Test
    @DisplayName("La fila de recordNow queda aunque la transaccion del llamador se revierta")
    void recordNowSurvivesTheRollbackOfTheCaller() {
        writable().executeWithoutResult(status -> {
            auditLogger.recordNow(line("REVERSAL_BLOCKED", AuditActor.system()));
            status.setRollbackOnly();
        });

        assertThat(count("audit_entries")).isEqualTo(1);
    }

    @Test
    @DisplayName("Una consulta en una transaccion de solo lectura tambien deja su fila, despues del commit")
    void aReadOnlyTransactionStoresItsLineAfterTheCommit() {
        TransactionTemplate readOnly = new TransactionTemplate(transactionManager);
        readOnly.setReadOnly(true);

        readOnly.executeWithoutResult(status -> auditLogger.record(line("COINS_HISTORY_QUERY", AuditActor.admin(ADMIN))));

        assertThat(count("audit_entries")).isEqualTo(1);
    }

    @Test
    @DisplayName("Si una fila no entra, el llamador no se entera y lo demas de su transaccion se confirma")
    void aFailedInsertDoesNotRollBackTheCaller() {
        String tooLong = "A" + "_LONG".repeat(20);

        try (LogCapture technical = LogCapture.start(AuditLogger.class, Level.ERROR)) {
            assertDoesNotThrow(() -> writable().executeWithoutResult(status -> {
                auditLogger.record(line(tooLong, AuditActor.system()));
                auditLogger.record(line("COINS_REVERSAL", AuditActor.system()));
            }));

            assertThat(technical.lines(Level.ERROR)).hasSize(1);
        }
        assertThat(jdbc.queryForList("SELECT action FROM audit_entries WHERE reference = ?", String.class, reference))
                .isEqualTo(List.of("COINS_REVERSAL"));
    }

    @Test
    @DisplayName("Una cuenta que no es UUID queda NULL y un actor que no es una persona guarda el usuario de sistema")
    void aNonUuidAccountIsNullAndAServiceIsTheSystemUser() {
        auditLogger.record(AuditEvent.of("LIFE_PURCHASE_REJECTED", AuditActor.service("market-service"),
                AuditResult.REJECTED).accountId("not-a-uuid").reference(reference).reason("ACCOUNT_NOT_FOUND").build());

        Map<String, Object> row = jdbc.queryForMap(
                "SELECT actor_type, actor, account_id, reason, created_user FROM audit_entries WHERE reference = ?",
                reference);
        assertThat(row).containsEntry("actor_type", "SERVICE")
                .containsEntry("actor", "market-service")
                .containsEntry("reason", "ACCOUNT_NOT_FOUND")
                .containsEntry("created_user", SystemActor.SYSTEM_USER_ID);
        assertThat(row.get("account_id")).isNull();
    }

    private TransactionTemplate writable() {
        return new TransactionTemplate(transactionManager);
    }

    private AuditEvent line(String action, AuditActor actor) {
        return AuditEvent.of(action, actor, AuditResult.SUCCESS).reference(reference).build();
    }

    private int count(String table) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE reference = ?",
                Integer.class, reference);
        return rows == null ? 0 : rows;
    }
}
