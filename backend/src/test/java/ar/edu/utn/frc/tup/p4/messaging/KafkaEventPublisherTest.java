package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El relay publicando a un Kafka real: el formato de cable que van a ver
 * Mercado, Motor, BackOffice, Roadmap y Notificaciones.
 */
class KafkaEventPublisherTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.events";
    private static final String PARTITION_KEY = "stu-8821:crs-14";
    private static final String PAYLOAD = "{\"correlation_id\": \"cmd-33a2\", \"amount\": 1500.00}";
    private static final int ROWS_PER_KEY = 5;

    @Autowired
    private OutboxEventPort outboxEventPort;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ProducerFactory<String, String> producerFactory;

    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @BeforeEach
    void limpiarOutbox() {
        jdbcTemplate.update("DELETE FROM outbox_events");
    }

    private String append(String eventType) {
        String eventId = UUID.randomUUID().toString();
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(new OutboxMessage(
                eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1",
                PARTITION_KEY, eventType, PAYLOAD)));
        return eventId;
    }

    /**
     * Busca en el topico el mensaje de ESE eventId. El topico es compartido
     * entre tests y sobrevive entre ellos, asi que quedarse con el primero que
     * aparece hace que un test lea el mensaje de otro.
     */
    private ConsumerRecord<String, String> consumeFor(String topic, String eventId) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 30_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(2))) {
                    if (record.value() != null && record.value().contains(eventId)) {
                        return record;
                    }
                }
            }
        }
        return null;
    }

    @Test
    @DisplayName("Tandas contra el broker real: cada clave llega en orden y todas quedan marcadas recien con el ack")
    void batchedRelayKeepsTheOrderOfEachKeyOnTheRealBroker() {
        List<String> keys = List.of("stu-k1:crs-14", "stu-k2:crs-14", "stu-k3:crs-14");
        Map<String, List<String>> writtenByKey = new LinkedHashMap<>();
        for (int round = 0; round < ROWS_PER_KEY; round++) {
            for (String key : keys) {
                String eventId = UUID.randomUUID().toString();
                transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(new OutboxMessage(
                        eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1", key, "HOLD_CREATED",
                        PAYLOAD)));
                writtenByKey.computeIfAbsent(key, k -> new ArrayList<>()).add(eventId);
            }
        }

        int published = relay.publishPending();

        assertEquals(keys.size() * ROWS_PER_KEY, published);
        assertEquals(0, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL", Integer.class),
                "el relay volvio: todo lo que salio ya tiene ack y quedo marcado");
        assertEquals(writtenByKey, consumeInOrder(TOPIC, writtenByKey),
                "cada clave tiene que llegar en el orden en que se escribio");
    }

    /** Los eventIds de esas claves, en el orden en que llegaron al topico. */
    private Map<String, List<String>> consumeInOrder(String topic, Map<String, List<String>> expected) {
        Set<String> wanted = new HashSet<>();
        expected.values().forEach(wanted::addAll);
        Map<String, List<String>> received = new LinkedHashMap<>();
        expected.keySet().forEach(key -> received.put(key, new ArrayList<>()));
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 30_000;
            int found = 0;
            while (found < wanted.size() && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(2))) {
                    String eventId = eventIdOf(record.value());
                    if (wanted.contains(eventId)) {
                        received.get(record.key()).add(eventId);
                        found++;
                    }
                }
            }
        }
        return received;
    }

    private String eventIdOf(String value) {
        try {
            return mapper.readTree(value).path("event_id").asText();
        } catch (JsonProcessingException e) {
            return "";
        }
    }

    @Test
    @DisplayName("El relay publica de verdad al broker, en el topico y con la key acordados")
    void relayPublishesToTheRealBroker() {
        String eventId = append("HOLD_CREATED");

        int published = relay.publishPending();

        assertEquals(1, published);
        ConsumerRecord<String, String> record = consumeFor(TOPIC, eventId);
        assertNotNull(record, "el mensaje tiene que llegar al topico resuelto por aggregate_type");
        assertEquals(PARTITION_KEY, record.key(), "la partition_key viaja como key del mensaje");
    }

    @Test
    @DisplayName("El payload viaja como objeto anidado, no como string escapado")
    void payloadTravelsAsANestedObject() throws Exception {
        String eventId = append("HOLD_CREATED");
        relay.publishPending();

        ConsumerRecord<String, String> record = consumeFor(TOPIC, eventId);
        assertNotNull(record);
        JsonNode json = mapper.readTree(record.value());

        assertTrue(json.get("payload").isObject(),
                "si payload saliera como string escapado, todos los consumidores tendrian que "
                        + "parsear dos veces y el contrato del PDF quedaria roto");
        assertEquals("cmd-33a2", json.get("payload").get("correlation_id").asText());
    }

    @Test
    @DisplayName("El sobre en el cable lleva los seis campos de contratos-kafka v3, en orden, y la organizacion")
    void wireEnvelopeMatchesTheAgreedContract() throws Exception {
        String eventId = append("HOLD_CREATED");
        relay.publishPending();

        ConsumerRecord<String, String> record = consumeFor(TOPIC, eventId);
        assertNotNull(record);
        JsonNode json = mapper.readTree(record.value());

        assertEquals(eventId, json.get("event_id").asText());
        assertEquals("HOLD_CREATED", json.get("event_type").asText());
        assertTrue(json.get("event_version").isInt(), "eventVersion viaja como entero JSON, no como texto");
        assertEquals(1, json.get("event_version").intValue());
        assertEquals("tema-08-accounting-service", json.get("producer").asText());
        assertTrue(json.get("timestamp").isTextual(), "el timestamp viaja como texto, no como numero");
        assertNotNull(OffsetDateTime.parse(json.get("timestamp").asText()),
                "el timestamp es una fecha ISO-8601");
        List<String> fields = new ArrayList<>();
        json.fieldNames().forEachRemaining(fields::add);
        assertEquals(List.of("event_id", "event_type", "event_version", "timestamp", "producer", "payload",
                "organization_id"), fields, "ningun campo de mas ni de menos en el sobre");
        assertEquals(TestOrganizations.TEST_ORGANIZATION_ID, json.get("organization_id").asText(),
                "el 7.o campo (P3, #351): la organizacion de la fila, la misma del header");
    }

    @Test
    @DisplayName("Texto JSON plano: el unico header es la organizacion, nunca el nombre de una clase Java")
    void doesNotLeakJavaTypeHeaders() {
        String eventId = append("HOLD_CREATED");
        relay.publishPending();

        ConsumerRecord<String, String> record = consumeFor(TOPIC, eventId);
        assertNotNull(record);
        List<String> names = new ArrayList<>();
        record.headers().forEach(header -> names.add(header.key()));
        assertEquals(List.of(OrganizationContext.KAFKA_HEADER), names,
                "un header __TypeId__ acoplaria a los otros servicios al nombre de una clase nuestra");
        assertEquals(TestOrganizations.TEST_ORGANIZATION_ID, new String(
                record.headers().lastHeader(OrganizationContext.KAFKA_HEADER).value(), StandardCharsets.UTF_8),
                "la organizacion de la fila, como texto: tambien va en el sobre");
    }

    @Test
    @DisplayName("Traza - con una traza vigente al escribir, el mensaje lleva traceparent, en texto W3C, y la organizacion")
    void carriesTheTraceAsItsOnlyHeader() {
        String traceparent = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
        TraceContext.Scope trace = TraceContext.open(traceparent);
        String eventId;
        try (trace) {
            eventId = append("HOLD_CREATED");
        }

        relay.publishPending();

        ConsumerRecord<String, String> record = consumeFor(TOPIC, eventId);
        assertNotNull(record);
        List<String> names = new ArrayList<>();
        record.headers().forEach(header -> names.add(header.key()));
        assertEquals(List.of(TraceContext.HEADER, OrganizationContext.KAFKA_HEADER), names,
                "contratos-kafka admite traceparent como texto; nunca un header con clases Java");
        assertEquals(traceparent, new String(record.headers().lastHeader(TraceContext.HEADER).value(),
                StandardCharsets.UTF_8));
    }

    @Test
    @DisplayName("Con el broker caido, cada envio espera como maximo el timeout del relay, no los 60 s por defecto")
    void producerBlocksNoLongerThanThePublishTimeout() {
        assertEquals(10_000L, producerFactory.getConfigurationProperties().get(ProducerConfig.MAX_BLOCK_MS_CONFIG));
    }
}
