package ar.edu.utn.frc.tup.p4.repositories.audit;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTableSizeMetricsJob;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * El tamano de las tablas de auditoria contra MySQL real (B2): el job mide
 * las espejo que existen hoy y audit_entries, con las filas exactas, y no
 * mide ninguna tabla de negocio.
 */
@TestPropertySource(properties = "app.audit.size-metrics.enabled=true")
class AuditTableSizeMetricsMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    /**
     * Las espejo que crean las migraciones hoy, escritas a mano y no con el
     * LIKE del reader: una espejo nueva se suma aca en el PR que la crea.
     */
    private static final List<String> MIRRORS = List.of("audit_entries_audit", "challenge_life_outcomes_audit",
            "challenge_result_revisions_audit",
            "challenge_settlements_audit", "cohort_archive_jobs_audit", "coin_holds_audit", "coins_ledgers_audit", "inventory_item_transitions_audit",
            "inventory_items_audit", "life_holds_audit", "lives_ledgers_audit",
            "outbox_events_audit", "processed_events_audit", "revoked_orders_audit", "student_accounts_audit");

    private final UUID account = UUID.randomUUID();

    @Autowired
    private AuditTableSizeMetricsJob job;

    @Autowired
    private AuditLogger auditLogger;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry meterRegistry;

    @AfterEach
    void cleanUp() {
        jdbc.update("DELETE FROM audit_entries_audit WHERE account_id = ?", account.toString());
        jdbc.update("DELETE FROM audit_entries WHERE account_id = ?", account.toString());
    }

    @Test
    @DisplayName("Mide las espejo de hoy y audit_entries, y ninguna tabla de negocio")
    void measuresEveryMirrorAndAuditEntries() {
        job.refresh();

        for (String table : MIRRORS) {
            assertThat(meterRegistry.find(AuditMetrics.TABLE_ROWS).tag("table", table).gauge())
                    .as("rows of %s", table).isNotNull();
        }
        assertThat(meterRegistry.find(AuditMetrics.TABLE_ROWS).tag("table", "audit_entries").gauge()).isNotNull();
        assertThat(meterRegistry.find(AuditMetrics.TABLE_ROWS).tag("table", "coins_ledgers").gauge()).isNull();
        assertThat(meterRegistry.find(AuditMetrics.TABLE_ROWS).gauges())
                .extracting(gauge -> gauge.getId().getTag("table"))
                .containsExactlyInAnyOrderElementsOf(Stream.concat(MIRRORS.stream(), Stream.of("audit_entries"))
                        .toList());
    }

    @Test
    @DisplayName("Las filas son las exactas y siguen a cada linea nueva; los bytes salen de information_schema")
    void rowsAreExactAndFollowNewLines() {
        job.refresh();
        double before = rows("audit_entries");
        assertThat(before).isEqualTo(count("audit_entries"));

        auditLogger.recordNow(AuditEvent.of("AUDIT_SIZE_PROBE", AuditActor.system(), AuditResult.SUCCESS)
                .accountId(account).build());
        job.refresh();

        assertThat(rows("audit_entries")).isEqualTo(before + 1);
        assertThat(rows("audit_entries_audit")).isEqualTo(count("audit_entries_audit"));
        // InnoDB reserva al menos una pagina por tabla e indice: nunca 0, aunque la estadistica sea vieja.
        assertThat(meterRegistry.get(AuditMetrics.TABLE_BYTES).tag("table", "audit_entries").gauge().value())
                .isPositive();
    }

    private double rows(String table) {
        return meterRegistry.get(AuditMetrics.TABLE_ROWS).tag("table", table).gauge().value();
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }
}
