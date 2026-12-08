package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.impl.catalog.ParameterCatalogPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OUT-09 of docs/test-plans/10: the catalog of parameters, read back from a real broker. Accounting declares it at
 * startup, with the owner as key and no organization. {@code ParameterCatalogPublisherTest} covers the content with
 * the outbox mocked; this class covers the way through the outbox and the relay.
 */
@TestPropertySource(properties = "app.catalog.publisher.enabled=true")
class ParameterCatalogKafkaIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.events";
    private static final String OWNER = "T08_ACCOUNTING";
    private static final long TIMEOUT_MILLIS = 60_000;

    @Autowired
    private ParameterCatalogPublisher publisher;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @AfterEach
    void deleteTheCatalogRows() {
        // Fixture-only DELETE: the outbox cleanup job is what removes them in production.
        jdbc.update("DELETE FROM outbox_events WHERE partition_key = ?", OWNER);
    }

    @Test
    void theCatalogReachesAccountingEventsWithTheOwnerAsKeyAndNoOrganization() throws Exception {
        publisher.publish();
        relay.publishPending();

        ConsumerRecord<String, String> record = catalogRecord();

        JsonNode envelope = mapper.readTree(record.value());
        JsonNode payload = envelope.path("payload");
        List<String> keys = new ArrayList<>();
        payload.path("parameters").forEach(parameter -> keys.add(parameter.path("param_key").asText()));
        assertAll(
                () -> assertEquals("PARAMETER_CATALOG_DECLARED", envelope.path("event_type").asText()),
                () -> assertEquals(OWNER, payload.path("owner_microservice").asText()),
                () -> assertFalse(envelope.hasNonNull("organization_id"), "the catalog is global"),
                () -> assertNull(record.headers().lastHeader("organization_id"), "the catalog is global"),
                () -> assertFalse(keys.isEmpty(), "the size of the catalog is in ParameterCatalogPublisherTest"),
                () -> assertTrue(keys.stream().allMatch(key -> key.startsWith("t08.")), keys.toString()),
                () -> assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE partition_key = ?"
                        + " AND published_at IS NULL", Integer.class, OWNER), "every snapshot left the outbox"));
    }

    private ConsumerRecord<String, String> catalogRecord() {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(TOPIC));
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (System.currentTimeMillis() < deadline) {
                relay.publishPending();
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (OWNER.equals(record.key())) {
                        return record;
                    }
                }
            }
        }
        throw new AssertionError("no " + OWNER + " message on " + TOPIC + " within " + TIMEOUT_MILLIS + " ms");
    }
}
