package ar.edu.utn.frc.tup.p4.services.messaging;

import java.time.Instant;
import java.util.Objects;

/**
 * Una lectura del backlog del outbox: lo que encontro OutboxBacklogMetricsJob
 * en su ultima corrida buena y cuando la hizo.
 * @param pending filas sin publicar
 * @param oldestPendingAgeSeconds segundos que esperaba la mas vieja, 0 si no habia
 * @param readAt instante en que se consulto la base
 */
public record OutboxBacklogReading(long pending, long oldestPendingAgeSeconds, Instant readAt) {

    /**
     * Valida la lectura.
     * @param pending filas sin publicar
     * @param oldestPendingAgeSeconds segundos que esperaba la mas vieja
     * @param readAt instante de la consulta
     */
    public OutboxBacklogReading {
        Objects.requireNonNull(readAt, "readAt");
        if (pending < 0 || oldestPendingAgeSeconds < 0) {
            throw new IllegalArgumentException("Outbox backlog values cannot be negative");
        }
    }
}
