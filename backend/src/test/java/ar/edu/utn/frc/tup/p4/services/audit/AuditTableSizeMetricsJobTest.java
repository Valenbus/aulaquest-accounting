package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTableSize;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditTableSizeReader;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.BadSqlGrammarException;

import java.sql.SQLException;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Los gauges de tamano de las tablas de auditoria: un par por tabla, solo con
 * el tag table, y la ultima medicion buena cuando la base falla.
 */
class AuditTableSizeMetricsJobTest {

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final AuditTableSizeReader reader = mock(AuditTableSizeReader.class);
    private AuditTableSizeMetricsJob job;

    @BeforeEach
    void setUp() {
        job = new AuditTableSizeMetricsJob(reader, new AuditMetrics(registry));
    }

    @Test
    @DisplayName("Cada tabla tiene su gauge de filas y de bytes, con el tag table y nada mas")
    void oneGaugePairPerTable() {
        when(reader.tables()).thenReturn(List.of("audit_entries", "coins_ledgers_audit"));
        when(reader.measure("coins_ledgers_audit")).thenReturn(new AuditTableSize("coins_ledgers_audit", 42, 65_536));
        when(reader.measure("audit_entries")).thenReturn(new AuditTableSize("audit_entries", 7, 32_768));

        job.refresh();

        assertThat(rows("coins_ledgers_audit")).isEqualTo(42);
        assertThat(registry.get(AuditMetrics.TABLE_BYTES).tag("table", "coins_ledgers_audit").gauge().value())
                .isEqualTo(65_536);
        assertThat(rows("audit_entries")).isEqualTo(7);
        assertThat(registry.get(AuditMetrics.TABLE_ROWS).tag("table", "audit_entries").gauge().getId().getTags())
                .hasSize(1);
    }

    @Test
    @DisplayName("Una medicion nueva pisa la anterior, sin registrar otro gauge")
    void aNewMeasureReplacesTheLastOne() {
        when(reader.tables()).thenReturn(List.of("audit_entries"));
        when(reader.measure("audit_entries")).thenReturn(new AuditTableSize("audit_entries", 7, 32_768))
                .thenReturn(new AuditTableSize("audit_entries", 9, 32_768));

        job.refresh();
        job.refresh();

        assertThat(rows("audit_entries")).isEqualTo(9);
        assertThat(registry.find(AuditMetrics.TABLE_ROWS).gauges()).hasSize(1);
    }

    @Test
    @DisplayName("Si la base falla, quedan los ultimos valores y no se lanza nada")
    void aFailedReadKeepsTheLastValues() {
        when(reader.tables()).thenReturn(List.of("audit_entries"))
                .thenThrow(new DataAccessResourceFailureException("db down"));
        when(reader.measure("audit_entries")).thenReturn(new AuditTableSize("audit_entries", 7, 32_768));
        job.refresh();

        assertThatCode(job::refresh).doesNotThrowAnyException();

        assertThat(rows("audit_entries")).isEqualTo(7);
    }

    @Test
    @DisplayName("Si falla una tabla, las demas se miden igual y la que fallo conserva su ultimo valor")
    void aFailedTableDoesNotStopTheOthers() {
        when(reader.tables()).thenReturn(List.of("audit_entries", "coins_ledgers_audit", "life_holds_audit"));
        when(reader.measure("audit_entries")).thenReturn(new AuditTableSize("audit_entries", 7, 32_768))
                .thenReturn(new AuditTableSize("audit_entries", 8, 32_768));
        when(reader.measure("coins_ledgers_audit")).thenReturn(new AuditTableSize("coins_ledgers_audit", 42, 65_536))
                .thenThrow(new BadSqlGrammarException("count", "SELECT COUNT(*)", new SQLException("gone")));
        when(reader.measure("life_holds_audit")).thenReturn(new AuditTableSize("life_holds_audit", 3, 16_384))
                .thenReturn(new AuditTableSize("life_holds_audit", 4, 16_384));
        job.refresh();

        assertThatCode(job::refresh).doesNotThrowAnyException();

        assertThat(rows("audit_entries")).isEqualTo(8);
        assertThat(rows("coins_ledgers_audit")).isEqualTo(42);
        assertThat(rows("life_holds_audit")).isEqualTo(4);
    }

    private double rows(String table) {
        return registry.get(AuditMetrics.TABLE_ROWS).tag("table", table).gauge().value();
    }
}
