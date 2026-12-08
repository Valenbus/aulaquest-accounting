package ar.edu.utn.frc.tup.p4.services.messaging;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.stereotype.Component;

/**
 * Health del outbox, con detalles en /actuator/health/messaging. Lee la ultima
 * lectura de OutboxBacklogMetricsJob, sin consultar la base. Nunca informa
 * DOWN: una demora sale como DELAYED, que no esta en el status.order, y el
 * agregado de Eureka y del ping sigue UP. OutboxHealthAggregationTest falla si
 * DELAYED entra al orden antes de UP (docs/observability/health.md).
 */
@Component
@ConditionalOnEnabledHealthIndicator("outbox")
@RequiredArgsConstructor
public class OutboxHealthIndicator implements HealthIndicator {

    /** La fila mas vieja espera mas que el umbral: el relay no esta publicando. */
    public static final Status DELAYED = new Status("DELAYED",
            "Outbox rows are waiting longer than the configured threshold");

    /** Motivo de UNKNOWN cuando el job todavia no corrio bien ninguna vez. */
    public static final String NO_READING_YET = "NO_READING_YET";

    /** Motivo de UNKNOWN cuando el job dejo de leer: parado o sin base. */
    public static final String READING_STALE = "READING_STALE";

    /** Lecturas que pueden faltar antes de dar la ultima por vieja. */
    private static final int STALE_AFTER_REFRESHES = 3;

    /** Ultima lectura del backlog. */
    private final OutboxBacklogState state;

    /** Umbral de demora y cadencia del job. */
    private final MessagingProperties properties;

    /**
     * Calcula el estado del outbox a partir de la ultima lectura.
     * @return UP, DELAYED o UNKNOWN, con contadores en los detalles y nunca ids
     */
    @Override
    public Health health() {
        Duration maxPendingAge = properties.getOutboxHealthMaxPendingAge();
        Optional<OutboxBacklogReading> latest = state.latest();
        if (latest.isEmpty()) {
            return Health.unknown()
                    .withDetail("reason", NO_READING_YET)
                    .withDetail("max_pending_age_seconds", maxPendingAge.toSeconds())
                    .build();
        }
        OutboxBacklogReading reading = latest.get();
        Health.Builder builder = Health.status(statusOf(reading, maxPendingAge))
                .withDetail("pending", reading.pending())
                .withDetail("oldest_pending_age_seconds", reading.oldestPendingAgeSeconds())
                .withDetail("max_pending_age_seconds", maxPendingAge.toSeconds())
                .withDetail("read_at", reading.readAt().toString());
        if (isStale(reading)) {
            builder.withDetail("reason", READING_STALE);
        }
        return builder.build();
    }

    private Status statusOf(OutboxBacklogReading reading, Duration maxPendingAge) {
        if (isStale(reading)) {
            return Status.UNKNOWN;
        }
        // Contra el Duration entero: un umbral de 1.5s no se redondea a 1s.
        boolean delayed = reading.pending() > 0
                && Duration.ofSeconds(reading.oldestPendingAgeSeconds()).compareTo(maxPendingAge) > 0;
        return delayed ? DELAYED : Status.UP;
    }

    private boolean isStale(OutboxBacklogReading reading) {
        Duration staleAfter = Duration.ofMillis(properties.getMetricsRefreshFixedDelay())
                .multipliedBy(STALE_AFTER_REFRESHES);
        return reading.readAt().plus(staleAfter).isBefore(Instant.now());
    }
}
