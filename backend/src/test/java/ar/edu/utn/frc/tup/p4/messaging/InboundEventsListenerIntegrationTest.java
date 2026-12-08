package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Flujo real publicado -> consumido contra Kafka y MySQL: el listener comun
 * sobre accounting.events con el grupo del servicio, el filtro por eventType,
 * la idempotencia del handler y el DLT de los mensajes mal formados.
 */
@TestPropertySource(properties = {
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.retry-backoff-millis=100"
})
class InboundEventsListenerIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.events";
    private static final String DLT = TOPIC + ".DLT";
    private static final String PROBE = "INBOUND_PROBE_REQUESTED";
    private static final String KEY = "stu-it:crs-it";

    /** Handler de prueba con la idempotencia real: registerIfAbsent en su transaccion. */
    @TestConfiguration
    static class ProbeHandlerConfig {

        @Bean
        List<String> processedProbes() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        List<String> attemptedProbes() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        InboundEventHandler probeHandler(ProcessedEventRepository processedEvents, TransactionTemplate transaction,
                                         List<String> processedProbes, List<String> attemptedProbes) {
            return new InboundEventHandler() {
                @Override
                public String topic() {
                    return TOPIC;
                }

                @Override
                public Set<String> eventTypes() {
                    return Set.of(PROBE);
                }

                @Override
                public void handle(InboundEvent event) {
                    attemptedProbes.add(event.eventId());
                    transaction.executeWithoutResult(status -> {
                        if (processedEvents.registerIfAbsent(event.eventId(), event.eventType(),
                                event.producer()) == 1) {
                            processedProbes.add(event.eventId());
                        }
                    });
                }
            };
        }
    }

    @Autowired
    private List<String> processedProbes;

    @Autowired
    private List<String> attemptedProbes;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    private static String envelope(String eventType, String eventId, String version) {
        return envelope(eventType, eventId, version, "tema-09-market-service");
    }

    private static String envelope(String eventType, String eventId, String version, String producer) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + eventType + "\",\"event_version\":" + version
                + ",\"timestamp\":\"2026-09-27T20:00:00Z\",\"producer\":\"" + producer + "\","
                + "\"payload\":{\"marker\":\"" + eventId + "\"}}";
    }

    private static void send(String value) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(TestOrganizations.kafkaRecord(TOPIC, KEY, value)).get(30, TimeUnit.SECONDS);
        }
    }

    private void awaitProcessed(String eventId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 60_000;
        while (!processedProbes.contains(eventId) && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(200);
        }
        assertFalse(!processedProbes.contains(eventId), "el evento " + eventId + " no se proceso a tiempo");
    }

    private static ConsumerRecord<String, String> findIn(String topic, String marker, long millis) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + millis;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(1))) {
                    if (record.value() != null && record.value().contains(marker)) {
                        return record;
                    }
                }
            }
        }
        return null;
    }

    @Test
    @DisplayName("El listener comun consume accounting.events con el grupo del servicio")
    void listenerUsesTheServiceGroup() {
        MessageListenerContainer container = listenerRegistry.getListenerContainer("accounting-inbound");

        assertNotNull(container);
        assertEquals("tema-08-accounting-service-group", container.getGroupId());
    }

    @Test
    @DisplayName("Caso feliz: el evento publicado llega al handler y se procesa")
    void publishedEventIsConsumed() throws Exception {
        String eventId = UUID.randomUUID().toString();

        send(envelope(PROBE, eventId, "1"));

        awaitProcessed(eventId);
    }

    @Test
    @DisplayName("Un duplicado (mismo eventId) se confirma sin reprocesar")
    void duplicateIsProcessedOnce() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String sentinel = UUID.randomUUID().toString();

        send(envelope(PROBE, eventId, "1"));
        send(envelope(PROBE, eventId, "1"));
        send(envelope(PROBE, sentinel, "1"));
        awaitProcessed(sentinel);

        assertEquals(1, processedProbes.stream().filter(eventId::equals).count(),
                "la segunda entrega del mismo eventId no vuelve a ejecutar el handler");
    }

    @Test
    @DisplayName("Un eventType ajeno se ignora y se confirma: no bloquea la particion ni va al DLT")
    void foreignEventTypeIsSkippedWithoutDeadLetter() throws Exception {
        String foreign = UUID.randomUUID().toString();
        String sentinel = UUID.randomUUID().toString();

        send(envelope("SOMETHING_FROM_ANOTHER_TEAM", foreign, "\"no importa\""));
        send(envelope(PROBE, sentinel, "1"));
        awaitProcessed(sentinel);

        assertNull(findIn(DLT, foreign, 5_000), "un tipo ajeno nunca va al DLT de Accounting");
    }

    @Test
    @DisplayName("eventVersion como texto va al DLT sin procesarse, con los bytes originales")
    void wrongEventVersionGoesToTheDeadLetterTopic() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String original = envelope(PROBE, eventId, "\"1\"");

        send(original);

        ConsumerRecord<String, String> dead = findIn(DLT, eventId, 60_000);
        assertNotNull(dead, "el mensaje mal formado tiene que quedar en accounting.events.DLT");
        assertEquals(original, dead.value());
        assertEquals(KEY, dead.key());
        assertFalse(processedProbes.contains(eventId));
    }

    // processed_events.source_service es VARCHAR(60): un producer mas largo hacia
    // fallar registerIfAbsent ("Data too long") y se trataba como falla tecnica.
    @Test
    @DisplayName("Un producer de mas de 60 caracteres va al DLT sin reintentos y sin tocar la base")
    void aProducerLongerThanItsColumnGoesToTheDeadLetterTopicWithoutRetries() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String original = envelope(PROBE, eventId, "1", "p".repeat(61));

        send(original);

        ConsumerRecord<String, String> dead = findIn(DLT, eventId, 60_000);
        assertNotNull(dead, "el sobre con un producer demasiado largo tiene que quedar en accounting.events.DLT");
        assertEquals(original, dead.value());
        assertFalse(attemptedProbes.contains(eventId), "un sobre mal formado nunca llega al handler");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId), "no queda ninguna fila de idempotencia");
    }

    @Test
    @DisplayName("Un producer de exactamente 60 caracteres se procesa")
    void aProducerThatFillsItsColumnIsProcessed() throws Exception {
        String eventId = UUID.randomUUID().toString();

        send(envelope(PROBE, eventId, "1", "p".repeat(60)));

        awaitProcessed(eventId);
    }
}
