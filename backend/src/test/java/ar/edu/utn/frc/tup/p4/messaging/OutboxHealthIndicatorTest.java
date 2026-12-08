package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogReading;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogState;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxHealthIndicator;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * El health del outbox a partir de la ultima lectura del job, sin base ni
 * contexto de Spring. OutboxHealthAggregationTest prueba que DELAYED no baja
 * el estado agregado.
 */
class OutboxHealthIndicatorTest {

    /** Umbral corto para que los casos se lean facil: 300 s. */
    private static final Duration MAX_PENDING_AGE = Duration.ofMinutes(5);

    /** Cadencia del job: con 30 s, una lectura es vieja pasados 90 s. */
    private static final long REFRESH_MILLIS = 30_000L;

    private final OutboxBacklogState state = new OutboxBacklogState();
    private final MessagingProperties properties = new MessagingProperties();
    private final OutboxHealthIndicator indicator = new OutboxHealthIndicator(state, properties);

    @BeforeEach
    void setUp() {
        properties.setOutboxHealthMaxPendingAge(MAX_PENDING_AGE);
        properties.setMetricsRefreshFixedDelay(REFRESH_MILLIS);
    }

    private void read(long pending, long oldestAgeSeconds) {
        state.record(new OutboxBacklogReading(pending, oldestAgeSeconds, Instant.now()));
    }

    @Test
    @DisplayName("Sin ninguna lectura todavia, el outbox es UNKNOWN con el motivo NO_READING_YET")
    void noReadingYetIsUnknown() {
        Health health = indicator.health();

        assertEquals(Status.UNKNOWN, health.getStatus());
        assertEquals(OutboxHealthIndicator.NO_READING_YET, health.getDetails().get("reason"));
        assertEquals(300L, health.getDetails().get("max_pending_age_seconds"));
    }

    @Test
    @DisplayName("Sin filas pendientes, el outbox esta UP")
    void emptyOutboxIsUp() {
        read(0, 0);

        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals(0L, health.getDetails().get("pending"));
        assertEquals(0L, health.getDetails().get("oldest_pending_age_seconds"));
        assertFalse(health.getDetails().containsKey("reason"));
    }

    @Test
    @DisplayName("Con filas pendientes que esperan menos que el umbral, el outbox sigue UP")
    void pendingRowsBelowTheThresholdAreUp() {
        read(12, 40);

        Health health = indicator.health();

        assertEquals(Status.UP, health.getStatus());
        assertEquals(12L, health.getDetails().get("pending"));
        assertEquals(40L, health.getDetails().get("oldest_pending_age_seconds"));
    }

    @Test
    @DisplayName("Un umbral con fraccion de segundo no se redondea: 1.5 s ya es DELAYED con 2 s de espera")
    void fractionalThresholdIsNotTruncated() {
        properties.setOutboxHealthMaxPendingAge(Duration.ofMillis(1_500));

        read(1, 1);
        assertEquals(Status.UP, indicator.health().getStatus());

        read(1, 2);
        assertEquals(OutboxHealthIndicator.DELAYED, indicator.health().getStatus());
    }

    @Test
    @DisplayName("Una fila que espera justo el umbral todavia no es una demora")
    void rowWaitingExactlyTheThresholdIsUp() {
        read(1, MAX_PENDING_AGE.toSeconds());

        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    @DisplayName("Una fila que espera mas que el umbral deja el outbox DELAYED")
    void rowWaitingLongerThanTheThresholdIsDelayed() {
        read(3, MAX_PENDING_AGE.toSeconds() + 1);

        Health health = indicator.health();

        assertEquals(OutboxHealthIndicator.DELAYED, health.getStatus());
        assertEquals("DELAYED", health.getStatus().getCode());
        assertEquals(3L, health.getDetails().get("pending"));
        assertEquals(301L, health.getDetails().get("oldest_pending_age_seconds"));
        assertEquals(300L, health.getDetails().get("max_pending_age_seconds"));
    }

    @Test
    @DisplayName("El umbral sale de la configuracion: con 1 minuto, 61 s ya es DELAYED")
    void thresholdComesFromTheProperties() {
        properties.setOutboxHealthMaxPendingAge(Duration.ofMinutes(1));
        read(1, 61);

        Health health = indicator.health();

        assertEquals(OutboxHealthIndicator.DELAYED, health.getStatus());
        assertEquals(60L, health.getDetails().get("max_pending_age_seconds"));
    }

    @Test
    @DisplayName("Una lectura de hace mas de tres ciclos del job es UNKNOWN, aunque dijera UP")
    void staleReadingIsUnknown() {
        state.record(new OutboxBacklogReading(0, 0, Instant.now().minus(Duration.ofMinutes(10))));

        Health health = indicator.health();

        assertEquals(Status.UNKNOWN, health.getStatus());
        assertEquals(OutboxHealthIndicator.READING_STALE, health.getDetails().get("reason"));
        assertEquals(0L, health.getDetails().get("pending"));
    }

    @Test
    @DisplayName("Una lectura vieja con demora tambien es UNKNOWN: no se sabe si sigue asi")
    void staleDelayedReadingIsUnknown() {
        state.record(new OutboxBacklogReading(5, 900, Instant.now().minus(Duration.ofMinutes(10))));

        assertEquals(Status.UNKNOWN, indicator.health().getStatus());
    }

    @Test
    @DisplayName("Una lectura dentro de los tres ciclos del job no es vieja")
    void recentReadingIsNotStale() {
        state.record(new OutboxBacklogReading(0, 0, Instant.now().minus(Duration.ofSeconds(60))));

        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    @DisplayName("La cadencia del job define cuando una lectura es vieja")
    void staleThresholdFollowsTheRefreshDelay() {
        properties.setMetricsRefreshFixedDelay(1_000L);
        state.record(new OutboxBacklogReading(0, 0, Instant.now().minus(Duration.ofSeconds(10))));

        assertEquals(Status.UNKNOWN, indicator.health().getStatus());
    }

    @Test
    @DisplayName("Los detalles son solo contadores y la fecha de la lectura, nunca ids")
    void detailsCarryOnlyCounters() {
        read(2, 10);

        Set<String> keys = indicator.health().getDetails().keySet();

        assertEquals(Set.of("pending", "oldest_pending_age_seconds", "max_pending_age_seconds", "read_at"), keys);
    }

    @Test
    @DisplayName("La lectura nueva reemplaza a la anterior")
    void newReadingReplacesTheOldOne() {
        read(4, 900);
        read(0, 0);

        assertEquals(Status.UP, indicator.health().getStatus());
    }

    @Test
    @DisplayName("Una lectura con valores negativos o sin fecha no se puede armar")
    void invalidReadingIsRejected() {
        Instant now = Instant.now();

        assertThrows(IllegalArgumentException.class, () -> new OutboxBacklogReading(-1, 0, now));
        assertThrows(IllegalArgumentException.class, () -> new OutboxBacklogReading(0, -1, now));
        assertThrows(NullPointerException.class, () -> new OutboxBacklogReading(0, 0, null));
    }
}
