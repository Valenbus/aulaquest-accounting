package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogMetricsJob;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogReading;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogState;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Los gauges del outbox, con las consultas reales contra MySQL.
 */
class OutboxBacklogMetricsJobTest extends AbstractMessagingIntegrationTest {

    @Autowired
    private OutboxBacklogMetricsJob job;

    @Autowired
    private OutboxEventPort outboxEventPort;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private OutboxBacklogState state;

    @BeforeEach
    void emptyOutbox() {
        jdbcTemplate.update("DELETE FROM outbox_events");
    }

    private void append() {
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(new OutboxMessage(
                UUID.randomUUID().toString(), AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1",
                "stu-1:crs-1", "HOLD_CREATED", "{}")));
    }

    private double gauge(String name) {
        return meterRegistry.get(name).gauge().value();
    }

    @Test
    @DisplayName("cuenta las filas pendientes y mide cuanto espera la mas vieja")
    void reportsPendingRowsAndTheOldestAge() {
        append();
        append();
        jdbcTemplate.update("UPDATE outbox_events SET created_datetime = UTC_TIMESTAMP() - INTERVAL 90 SECOND, "
                + "pending_since_datetime = UTC_TIMESTAMP() - INTERVAL 90 SECOND "
                + "ORDER BY id LIMIT 1");

        job.refresh();

        assertEquals(2, gauge(MessagingMetrics.OUTBOX_PENDING));
        double age = gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE);
        assertTrue(age >= 90 && age < 150, "la mas vieja espera unos 90 s, fue " + age);
    }

    @Test
    @DisplayName("deja la misma lectura para el health, con el instante en que leyo")
    void leavesTheReadingForTheHealth() {
        append();
        jdbcTemplate.update("UPDATE outbox_events SET created_datetime = UTC_TIMESTAMP() - INTERVAL 90 SECOND, "
                + "pending_since_datetime = UTC_TIMESTAMP() - INTERVAL 90 SECOND");
        Instant before = Instant.now().minus(Duration.ofSeconds(1));

        job.refresh();

        OutboxBacklogReading reading = state.latest().orElseThrow();
        assertEquals(1, reading.pending());
        assertEquals((long) gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE), reading.oldestPendingAgeSeconds());
        assertTrue(reading.readAt().isAfter(before), "readAt es el instante de la corrida, fue " + reading.readAt());
    }

    @Test
    @DisplayName("MSG-08: un UPDATE a mano no reinicia la antiguedad; el rearmado de un reenvio si")
    void onlyARearmRestartsThePendingClock() {
        OutboxMessage message = new OutboxMessage(UUID.randomUUID().toString(),
                AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1", "stu-1:crs-1", "HOLD_CREATED", "{}");
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(message));
        jdbcTemplate.update("UPDATE outbox_events SET pending_since_datetime = UTC_TIMESTAMP() - INTERVAL 90 SECOND");
        // Una correccion a mano de la fila (revision de #540) toca last_updated_datetime, no el reloj.
        jdbcTemplate.update("UPDATE outbox_events SET last_updated_user = ?", UUID.randomUUID().toString());

        job.refresh();
        double beforeResend = gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE);

        jdbcTemplate.update("UPDATE outbox_events SET published_at = UTC_TIMESTAMP()");
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.resend(message));
        job.refresh();
        double afterResend = gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE);

        assertTrue(beforeResend >= 90 && beforeResend < 150, "sigue esperando desde antes: " + beforeResend);
        assertTrue(afterResend < 30, "el reenvio la deja pendiente desde ahora: " + afterResend);
    }

    @Test
    @DisplayName("las filas ya publicadas no cuentan, y sin pendientes la antiguedad es 0")
    void publishedRowsDoNotCount() {
        append();
        jdbcTemplate.update("UPDATE outbox_events SET published_at = UTC_TIMESTAMP()");

        job.refresh();

        assertEquals(0, gauge(MessagingMetrics.OUTBOX_PENDING));
        assertEquals(0, gauge(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE));
    }
}
