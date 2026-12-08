package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.DeadLetterReason;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.InboundResult;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.PublishResult;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.distribution.CountAtBucket;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Nombres y tags de las metricas de mensajeria: son el contrato con el
 * tablero de Grafana, asi que un cambio aca tiene que ser a proposito.
 */
class MessagingMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final MessagingMetrics metrics = new MessagingMetrics(registry);

    @Test
    @DisplayName("el relay cuenta cada resultado por separado, en minusculas")
    void countsEachPublishResult() {
        metrics.outboxPublish(PublishResult.PUBLISHED);
        metrics.outboxPublish(PublishResult.PUBLISHED);
        metrics.outboxPublish(PublishResult.TRANSIENT_FAILURE);

        assertEquals(2, registry.get("accounting.messaging.outbox.publish").tag("result", "published")
                .counter().count());
        assertEquals(1, registry.get("accounting.messaging.outbox.publish").tag("result", "transient_failure")
                .counter().count());
    }

    @Test
    @DisplayName("cada resultado del relay existe en 0 desde el arranque (#511, OBS-06)")
    void registersEveryPublishResultAtZero() {
        for (PublishResult result : PublishResult.values()) {
            assertEquals(0, registry.get("accounting.messaging.outbox.publish")
                    .tag("result", result.name().toLowerCase(java.util.Locale.ROOT)).counter().count());
        }
        assertEquals(PublishResult.values().length,
                registry.get("accounting.messaging.outbox.publish").counters().size());
    }

    @Test
    @DisplayName("registerTopics deja en 0 entrada y DLT del listener comun, y solo DLT de los listeners propios")
    void registersTopicSeriesAtZero() {
        metrics.registerTopics(java.util.List.of("market.events"), java.util.List.of("courses.events"));

        for (InboundResult result : InboundResult.values()) {
            assertEquals(0, registry.get("accounting.messaging.inbound").tag("topic", "market.events")
                    .tag("result", result.name().toLowerCase(java.util.Locale.ROOT)).counter().count());
        }
        for (String topic : java.util.List.of("market.events", "courses.events")) {
            for (DeadLetterReason reason : DeadLetterReason.values()) {
                assertEquals(0, registry.get("accounting.messaging.dlt").tag("topic", topic)
                        .tag("reason", reason.name().toLowerCase(java.util.Locale.ROOT)).counter().count());
            }
        }
        assertTrue(registry.find("accounting.messaging.inbound").tag("topic", "courses.events").counters()
                .isEmpty(), "courses.events no pasa por el listener comun");
    }

    @Test
    @DisplayName("el listener comun cuenta por topico y resultado")
    void countsInboundByTopicAndResult() {
        metrics.inbound("challenges.events", InboundResult.IGNORED);
        metrics.inbound("accounting.events", InboundResult.MALFORMED);

        assertEquals(1, registry.get("accounting.messaging.inbound")
                .tags("topic", "challenges.events", "result", "ignored").counter().count());
        assertEquals(1, registry.get("accounting.messaging.inbound")
                .tags("topic", "accounting.events", "result", "malformed").counter().count());
    }

    @Test
    @DisplayName("un duplicado sin eventType se cuenta como unknown, sin romper")
    void countsDuplicatesByEventType() {
        metrics.duplicate("HOLD_CREATE_REQUESTED");
        metrics.duplicate(null);

        assertEquals(1, registry.get("accounting.messaging.inbound.duplicate")
                .tag("event_type", "HOLD_CREATE_REQUESTED").counter().count());
        assertEquals(1, registry.get("accounting.messaging.inbound.duplicate")
                .tag("event_type", "unknown").counter().count());
    }

    @Test
    @DisplayName("el DLT se cuenta por topico original y motivo")
    void countsDeadLettersByTopicAndReason() {
        metrics.deadLetter("challenges.events", DeadLetterReason.MALFORMED);

        assertEquals(1, registry.get("accounting.messaging.dlt")
                .tags("topic", "challenges.events", "reason", "malformed").counter().count());
    }

    @Test
    @DisplayName("los gauges del outbox muestran el ultimo backlog informado")
    void gaugesShowTheLastBacklog() {
        assertEquals(0, registry.get("accounting.messaging.outbox.pending").gauge().value());

        metrics.outboxBacklog(7, 42);

        assertEquals(7, registry.get("accounting.messaging.outbox.pending").gauge().value());
        assertEquals(42, registry.get("accounting.messaging.outbox.oldest.pending.age").gauge().value());
    }

    @Test
    @DisplayName("el lag de publicacion existe desde el arranque, sin tags y con los limites del histograma")
    void publishLagExistsFromStartWithItsBuckets() {
        Timer lag = registry.get("accounting.messaging.outbox.publish.lag").timer();

        assertEquals("accounting.messaging.outbox.publish.lag", MessagingMetrics.OUTBOX_PUBLISH_LAG);
        assertEquals(0, lag.count(), "la serie nace en 0, antes de la primera publicacion");
        assertTrue(lag.getId().getTags().isEmpty(), "sin tags: una sola serie");
        double[] bounds = Arrays.stream(lag.takeSnapshot().histogramCounts())
                .mapToDouble(bucket -> bucket.bucket(TimeUnit.SECONDS)).toArray();
        assertArrayEquals(new double[] {0.1, 0.25, 0.5, 1, 2, 3, 5, 10, 30, 60}, bounds, 1e-9);
    }

    @Test
    @DisplayName("el lag registra cada espera y descarta una negativa, que solo vendria de relojes desfasados")
    void publishLagRecordsEachWaitAndIgnoresNegatives() {
        metrics.outboxPublishLag(Duration.ofMillis(800));
        metrics.outboxPublishLag(Duration.ofMillis(4200));
        metrics.outboxPublishLag(Duration.ofMillis(-300));

        Timer lag = registry.get(MessagingMetrics.OUTBOX_PUBLISH_LAG).timer();
        assertEquals(2, lag.count());
        assertEquals(5.0, lag.totalTime(TimeUnit.SECONDS), 1e-9);
        CountAtBucket[] buckets = lag.takeSnapshot().histogramCounts();
        assertEquals(1, buckets[3].count(), "0,8 s cae en el limite de 1 s");
        assertEquals(2, buckets[6].count(), "los dos caen en el limite de 5 s, que es acumulativo");
    }
}
