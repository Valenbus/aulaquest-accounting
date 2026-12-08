package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTableSize;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Metricas de auditoria: las lineas que escribe AuditLogger, por accion y
 * resultado (B4), cuanto ocupa cada tabla de auditoria (B2) y lo que borra la
 * retencion. El tag table toma los nombres del esquema y action las acciones
 * del codigo: conjuntos fijos que solo cambian con el codigo.
 */
@Component
public class AuditMetrics {

    /** Lineas de auditoria escritas, por accion y resultado. */
    public static final String LINES = "accounting.audit.lines";

    /** Filas por tabla de auditoria. */
    public static final String TABLE_ROWS = "accounting.audit.table.rows";

    /** Datos mas indices por tabla de auditoria, en bytes. */
    public static final String TABLE_BYTES = "accounting.audit.table.bytes";

    /** Filas de auditoria borradas por la retencion, por tabla. */
    public static final String RETENTION_ROWS = "accounting.audit.retention.rows";

    /** Corridas de la retencion, por resultado y motivo. */
    public static final String RETENTION_RUNS = "accounting.audit.retention.runs";

    /** Registro de Micrometer de la aplicacion. */
    private final MeterRegistry registry;

    /** Valor de cada gauge de filas, por tabla. */
    private final Map<String, AtomicLong> rows = new ConcurrentHashMap<>();

    /** Valor de cada gauge de bytes, por tabla. */
    private final Map<String, AtomicLong> bytes = new ConcurrentHashMap<>();

    /**
     * Arma las metricas; cada tabla registra sus gauges en su primera medicion.
     * @param meterRegistry registro de Micrometer de la aplicacion
     */
    public AuditMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            retentionRows(table.name());
        }
        for (RetentionRun run : RetentionRun.values()) {
            retentionRun(run);
        }
    }

    /** Como termino una corrida de la retencion: el valor de result y de reason. */
    public enum RetentionRun {
        /** Leyo los plazos y reviso todas las cohortes. */
        COMPLETED("completed", "none"),
        /** Backoffice no contesto: no se borro nada. */
        BACKOFFICE_UNAVAILABLE("skipped", "backoffice_unavailable"),
        /** Backoffice contesto un PAR-16 invalido: no se borro nada. */
        INVALID_PARAMETERS("skipped", "invalid_parameters"),
        /** La base fallo en alguna cohorte: las demas siguieron. */
        DATABASE_FAILURE("failed", "database"),
        /** Una organizacion fallo por algo inesperado; las demas siguieron. */
        UNEXPECTED_FAILURE("failed", "unexpected");

        /** Valor del tag result. */
        private final String resultTag;
        /** Valor del tag reason. */
        private final String reasonTag;

        RetentionRun(String result, String reason) {
            this.resultTag = result;
            this.reasonTag = reason;
        }
    }

    /**
     * Cuenta filas borradas por la retencion. Las series de las tablas
     * alcanzadas existen en 0 desde el arranque.
     * @param table la tabla de auditoria
     * @param deleted cuantas filas se borraron
     */
    public void retentionPurged(String table, int deleted) {
        retentionRows(table).increment(deleted);
    }

    /**
     * Cuenta una corrida de la retencion. Las series existen en 0 desde el arranque.
     * @param run como termino
     */
    public void retentionRunFinished(RetentionRun run) {
        retentionRun(run).increment();
    }

    private Counter retentionRows(String table) {
        return Counter.builder(RETENTION_ROWS)
                .description("Audit rows deleted by the retention, by table")
                .tag("table", table)
                .register(registry);
    }

    private Counter retentionRun(RetentionRun run) {
        return Counter.builder(RETENTION_RUNS)
                .description("Audit retention runs, by result and reason")
                .tag("result", run.resultTag)
                .tag("reason", run.reasonTag)
                .register(registry);
    }

    /**
     * Cuenta una linea de auditoria ya escrita. Las series nacen con su primera
     * linea: las acciones son demasiadas para registrarlas todas en 0.
     * @param action la accion, en mayusculas con guion bajo
     * @param result como termino
     */
    public void line(String action, AuditResult result) {
        Counter.builder(LINES)
                .description("Audit lines written, by action and result")
                .tag("action", action.toLowerCase(Locale.ROOT))
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry)
                .increment();
    }

    /**
     * Deja la ultima medicion de una tabla en sus dos gauges.
     * @param size medicion de la tabla
     */
    public void tableSize(AuditTableSize size) {
        gauge(rows, TABLE_ROWS, "Rows of an audit table", size.table(), null).set(size.rows());
        gauge(bytes, TABLE_BYTES, "Data and index bytes of an audit table, as information_schema reports them",
                size.table(), "bytes").set(size.bytes());
    }

    private AtomicLong gauge(Map<String, AtomicLong> values, String name, String description, String table,
                             String unit) {
        return values.computeIfAbsent(table, key -> {
            AtomicLong value = new AtomicLong();
            Gauge.Builder<AtomicLong> builder = Gauge.builder(name, value, AtomicLong::get)
                    .description(description)
                    .tag("table", key);
            if (unit != null) {
                builder.baseUnit(unit);
            }
            builder.register(registry);
            return value;
        });
    }
}
