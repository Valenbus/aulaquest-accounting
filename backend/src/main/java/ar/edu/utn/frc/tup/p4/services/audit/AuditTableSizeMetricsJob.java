package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.repositories.audit.AuditTableSizeReader;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Mide las tablas de auditoria y actualiza sus gauges (B2). Consulta la base
 * aca, una vez por hora, y no en cada scrape de Prometheus. Solo mide: la
 * politica de retencion (docs/observability/audit.md) no borra nada.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.audit.size-metrics.enabled", havingValue = "true")
@Slf4j
public class AuditTableSizeMetricsJob {

    /** Lectura del tamano de las tablas. */
    private final AuditTableSizeReader reader;

    /** Gauges que se actualizan. */
    private final AuditMetrics metrics;

    /**
     * Mide cada tabla de auditoria. Si la base falla, deja los ultimos valores
     * y reintenta en la proxima corrida; si falla una sola tabla (por ejemplo,
     * una migracion la borro entre la lista y su medicion), mide las demas.
     */
    @Scheduled(initialDelayString = "${app.audit.size-metrics.initial-delay:60000}",
            fixedDelayString = "${app.audit.size-metrics.fixed-delay:3600000}")
    public void refresh() {
        List<String> tables;
        try {
            tables = reader.tables();
        } catch (DataAccessException e) {
            log.warn("No se pudo medir el tamano de las tablas de auditoria; se reintenta en la proxima corrida: {}",
                    e.toString());
            return;
        }
        for (String table : tables) {
            try {
                metrics.tableSize(reader.measure(table));
            } catch (DataAccessException e) {
                log.warn("No se pudo medir la tabla de auditoria {}; queda su ultimo valor: {}", table, e.toString());
            }
        }
    }
}
