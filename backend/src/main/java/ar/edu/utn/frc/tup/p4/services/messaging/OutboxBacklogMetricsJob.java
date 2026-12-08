package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import java.time.Instant;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Actualiza los gauges del outbox: filas sin publicar y antiguedad de la mas
 * vieja. Consulta la base aca, cada 30 s, y no en cada scrape de Prometheus.
 * La misma lectura queda en OutboxBacklogState para el health del outbox.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxBacklogMetricsJob {

    /** Acceso Spring Data a la tabla de outbox. */
    private final JpaOutboxEventRepository outboxRepository;

    /** Gauges que se actualizan. */
    private final MessagingMetrics metrics;

    /** Ultima lectura buena, para OutboxHealthIndicator. */
    private final OutboxBacklogState state;

    /**
     * Lee el backlog del outbox y actualiza los gauges y la ultima lectura. Si
     * la base falla, deja los ultimos valores y reintenta en la proxima corrida:
     * la lectura vieja envejece y el health la informa como UNKNOWN.
     */
    @Scheduled(fixedDelayString = "${accounting.messaging.metrics-refresh-fixed-delay:30000}")
    public void refresh() {
        try {
            long pending = outboxRepository.countByPublishedAtIsNull();
            Long oldestAge = outboxRepository.findOldestPendingAgeSeconds();
            long age = oldestAge == null ? 0L : Math.max(0L, oldestAge);
            metrics.outboxBacklog(pending, age);
            state.record(new OutboxBacklogReading(pending, age, Instant.now()));
        } catch (DataAccessException e) {
            log.warn("No se pudieron actualizar las metricas del outbox; se reintenta en la proxima corrida: {}",
                    e.toString());
        }
    }
}
