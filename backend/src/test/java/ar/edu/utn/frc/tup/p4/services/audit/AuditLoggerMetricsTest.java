package ar.edu.utn.frc.tup.p4.services.audit;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * accounting.audit.lines cuenta las mismas lineas que salen en el log: con
 * record, despues del commit y nunca si se revierte; con recordNow, en el
 * momento. Cada serie lleva la accion y el resultado en minusculas. Si
 * contar falla, la linea y su fila salen igual.
 */
class AuditLoggerMetricsTest {

    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final AuditLogger auditLogger = new AuditLogger(null, new AuditMetrics(registry));

    /** Transacciones reales (JDBC sobre H2 en memoria), sin contexto de Spring. */
    private final TransactionTemplate transaction = new TransactionTemplate(new DataSourceTransactionManager(
            new DriverManagerDataSource("jdbc:h2:mem:audit-logger-metrics-test;DB_CLOSE_DELAY=-1")));

    @Test
    @DisplayName("Sin transaccion, la linea se cuenta en el momento, con la accion y el resultado")
    void countsALineWithItsActionAndResult() {
        auditLogger.record(event("COINS_REVERSAL", AuditResult.REJECTED));

        assertThat(lines("coins_reversal", "rejected")).isEqualTo(1);
        assertThat(registry.get(AuditMetrics.LINES).counter().getId().getTags()).hasSize(2);
    }

    @Test
    @DisplayName("Con record en una transaccion, se cuenta recien con el commit")
    void recordCountsAfterTheCommit() {
        transaction.executeWithoutResult(status -> {
            auditLogger.record(event("COINS_REVERSAL", AuditResult.SUCCESS));
            assertThat(registry.find(AuditMetrics.LINES).counter()).isNull();
        });

        assertThat(lines("coins_reversal", "success")).isEqualTo(1);
    }

    @Test
    @DisplayName("Si la transaccion se revierte, la linea no sale y no se cuenta")
    void aRolledBackLineIsNotCounted() {
        transaction.executeWithoutResult(status -> {
            auditLogger.record(event("COINS_REVERSAL", AuditResult.SUCCESS));
            status.setRollbackOnly();
        });

        assertThat(registry.find(AuditMetrics.LINES).counter()).isNull();
    }

    @Test
    @DisplayName("Un CRITICAL con recordNow se cuenta aunque la transaccion se revierta")
    void aCriticalWithRecordNowIsCountedEvenOnRollback() {
        transaction.executeWithoutResult(status -> {
            auditLogger.recordNow(event("HOLD_CONFIRM_INVARIANT", AuditResult.CRITICAL));
            status.setRollbackOnly();
        });

        assertThat(lines("hold_confirm_invariant", "critical")).isEqualTo(1);
    }

    @Test
    @DisplayName("Sin metricas (la forma de los tests sin contexto) audita igual")
    void withoutMetricsItStillAudits() {
        AuditLogger plain = new AuditLogger();

        plain.record(event("COINS_REVERSAL", AuditResult.SUCCESS));

        assertThat(registry.find(AuditMetrics.LINES).counter()).isNull();
    }

    @Test
    @DisplayName("Con REQUIRES_NEW, se cuenta con el commit de la interna aunque la externa se revierta")
    void aRequiresNewLineIsCountedWithItsOwnCommit() {
        TransactionTemplate inner = new TransactionTemplate(transaction.getTransactionManager());
        inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);

        transaction.executeWithoutResult(outer -> {
            inner.executeWithoutResult(status -> auditLogger.record(event("COINS_REVERSAL", AuditResult.REJECTED)));
            outer.setRollbackOnly();
        });

        assertThat(lines("coins_reversal", "rejected")).isEqualTo(1);
    }

    @Test
    @DisplayName("Si contar falla, record y recordNow no lanzan y la fila se guarda igual, tambien en solo lectura")
    void aFailingMetricNeverLosesTheEntry() {
        List<String> stored = new ArrayList<>();
        AuditEntryStore store = new AuditEntryStore() {
            @Override
            public void insert(AuditEntry entry) {
                stored.add("current:" + entry.action());
            }

            @Override
            public void insertApart(AuditEntry entry) {
                stored.add("apart:" + entry.action());
            }
        };
        AuditLogger failing = new AuditLogger(store, new AuditMetrics(registry) {
            @Override
            public void line(String action, AuditResult result) {
                throw new IllegalStateException("registry broken");
            }
        });
        TransactionTemplate readOnly = new TransactionTemplate(transaction.getTransactionManager());
        readOnly.setReadOnly(true);

        assertThatCode(() -> {
            readOnly.executeWithoutResult(status -> failing.record(event("AUDIT_TRAIL_QUERY", AuditResult.SUCCESS)));
            failing.recordNow(event("HOLD_CONFIRM_INVARIANT", AuditResult.CRITICAL));
            failing.record(event("COINS_REVERSAL", AuditResult.SUCCESS));
        }).doesNotThrowAnyException();

        assertThat(stored).containsExactly("apart:AUDIT_TRAIL_QUERY", "apart:HOLD_CONFIRM_INVARIANT",
                "apart:COINS_REVERSAL");
    }

    private static AuditEvent event(String action, AuditResult result) {
        return AuditEvent.of(action, AuditActor.admin(ADMIN), result).build();
    }

    private double lines(String action, String result) {
        Counter counter = registry.get(AuditMetrics.LINES).tag("action", action).tag("result", result).counter();
        return counter.count();
    }
}
