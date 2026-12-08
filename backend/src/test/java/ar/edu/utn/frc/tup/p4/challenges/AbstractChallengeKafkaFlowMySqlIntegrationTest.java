package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.ListOffsetsResult.ListOffsetsResultInfo;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.PartitionInfo;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.errors.InvalidReplicationFactorException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Challenge flow over a real Kafka broker and the real listener.
 * <p>Broker and consumer group are its own: two cached contexts with
 * consumers on one group split the partitions and lose messages.
 * <p>The offset is committed after the handler's transaction, so once
 * the group reaches the end of the topic, everything was processed.
 */
@TestPropertySource(properties = {
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.consumer-group-id=" + AbstractChallengeKafkaFlowMySqlIntegrationTest.GROUP,
        "accounting.messaging.retry-backoff-millis=100",
        // Same 3 attempts as the fixed wait, for a Courses outage (LifeParametersUnavailableException).
        "accounting.messaging.dependency-retry-initial-millis=100",
        "accounting.messaging.dependency-retry-multiplier=1.0",
        "accounting.messaging.dependency-retry-max-elapsed-millis=200",
        "accounting.messaging.scheduling-enabled=false",
        // On here and not in a subclass: a subclass with its own properties is a second context whose
        // consumers share the group of this one and lose half of the messages.
        "app.challenges.rectification.enabled=true",
        "app.lives.purchase.enabled=true",
        // Spring Test pauses the context after each class and restarts it:
        // with 3 consumers on 1 partition the group rebalances, a record can
        // move to another thread between retries and be counted again. The
        // threads are tested in InboundConcurrencyIntegrationTest.
        "accounting.messaging.inbound-concurrency=1",
        "accounting.messaging.challenges-concurrency=1"
})
abstract class AbstractChallengeKafkaFlowMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    /** Consumer group of this context, different from every other class's. */
    static final String GROUP = "tema-08-test-challenges-kafka-flow";
    protected static final String CHALLENGES_DLT = CHALLENGES_EVENTS + ".DLT";
    protected static final String CHALLENGE_COMPLETED = "CHALLENGE_COMPLETED";
    private static final long TIMEOUT_MILLIS = 60_000;
    private static final long ADMIN_TIMEOUT_SECONDS = 30;
    private static final long CREATE_TOPICS_TIMEOUT_MILLIS = 60_000;
    private static final long CREATE_TOPICS_RETRY_PAUSE_MILLIS = 500;

    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.0"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "true");

    static {
        KAFKA.start();
        createTopics();
    }

    @Autowired
    private MeterRegistry registry;

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    // ---- topics ------------------------------------------------------

    /**
     * Creates the topics the listener reads and their DLTs, one partition
     * each, and waits for it: auto-create would use the broker's default.
     */
    private static void createTopics() {
        List<String> names = new ArrayList<>();
        for (String topic : List.of(CHALLENGES_EVENTS, ACCOUNTING_EVENTS, MARKET_EVENTS)) {
            names.add(topic);
            names.add(topic + ".DLT");
        }
        try (Admin admin = Admin.create(adminConfig())) {
            createTopicsRetrying(admin, names);
            admin.describeTopics(names).allTopicNames().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .forEach((name, description) -> {
                        if (description.partitions().size() != 1) {
                            throw new IllegalStateException("topic " + name + " should have 1 partition but has "
                                    + description.partitions().size());
                        }
                    });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while creating the test topics", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not create the test topics: " + names, e);
        }
    }

    // Con la suite completa la maquina va cargada y el broker puede tardar
    // en responder (TimeoutException) o quedar un rato "fenced" y rechazar
    // con InvalidReplicationFactorException; se recupera solo. Se reintenta
    // solo eso, hasta un plazo total. Un intento anterior pudo crear parte
    // de los topicos: uno que ya existe no es error. Lo demas corta.
    private static void createTopicsRetrying(Admin admin, List<String> names)
            throws InterruptedException, ExecutionException, TimeoutException {
        long deadline = System.currentTimeMillis() + CREATE_TOPICS_TIMEOUT_MILLIS;
        while (true) {
            try {
                createMissingTopics(admin, names, deadline);
                return;
            } catch (ExecutionException | TimeoutException e) {
                if (!isTransientBrokerFailure(e) || System.currentTimeMillis() >= deadline) {
                    throw e;
                }
                Thread.sleep(CREATE_TOPICS_RETRY_PAUSE_MILLIS);
            }
        }
    }

    private static void createMissingTopics(Admin admin, List<String> names, long deadline)
            throws InterruptedException, ExecutionException, TimeoutException {
        Map<String, KafkaFuture<Void>> results =
                admin.createTopics(names.stream().map(name -> new NewTopic(name, 1, (short) 1)).toList()).values();
        for (KafkaFuture<Void> result : results.values()) {
            long remaining = Math.max(1, deadline - System.currentTimeMillis());
            try {
                result.get(Math.min(remaining, TimeUnit.SECONDS.toMillis(ADMIN_TIMEOUT_SECONDS)),
                        TimeUnit.MILLISECONDS);
            } catch (ExecutionException e) {
                if (!(e.getCause() instanceof TopicExistsException)) {
                    throw e;
                }
            }
        }
    }

    private static boolean isTransientBrokerFailure(Exception e) {
        if (e instanceof TimeoutException) {
            return true;
        }
        Throwable cause = e.getCause();
        return cause instanceof org.apache.kafka.common.errors.TimeoutException
                || cause instanceof InvalidReplicationFactorException;
    }

    // ---- publishing --------------------------------------------------

    /** The contratos-kafka v5 envelope, as the dispatcher tests build it. */
    protected static String envelope(String eventId, String eventType, String producer, String payload) {
        return """
                {"event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "2026-09-28T12:00:00Z",
                 "producer": "%s", "payload": %s}
                """.formatted(eventId, eventType, producer, payload);
    }

    /** Publishes one message keyed studentId:courseId and waits for the ack. */
    protected void send(String topic, String key, String json) throws Exception {
        send(TestOrganizations.kafkaRecord(topic, key, json));
    }

    /**
     * Publishes one message with the organization_id header of a chosen organization, or without that header.
     * @param organization the value of the header; null sends no header
     */
    protected void sendWithOrganization(String topic, String key, String json, String organization)
            throws Exception {
        ProducerRecord<String, String> record = new ProducerRecord<>(topic, key, json);
        if (organization != null) {
            record.headers().add("organization_id", organization.getBytes(StandardCharsets.UTF_8));
        }
        send(record);
    }

    private static void send(ProducerRecord<String, String> record) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(record).get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
    }

    // ---- reading the broker ------------------------------------------

    /**
     * End offsets of the topic right now. Take them before publishing:
     * {@link #awaitMessages} reads from there. A missing topic is empty.
     * @return the offset the next message of each partition will get
     */
    protected Map<TopicPartition, Long> endOffsets(String topic) {
        try (KafkaConsumer<String, String> consumer = reader()) {
            List<TopicPartition> partitions = partitionsOf(consumer, topic);
            return partitions.isEmpty() ? Map.of() : Map.copyOf(consumer.endOffsets(partitions));
        }
    }

    /**
     * Reads the topic from the offsets taken before publishing until it
     * finds the expected number of messages of that eventType (null: any)
     * that mention the marker, or time runs out. Fails if the number
     * found differs. An extra message that arrives later is not seen.
     * @return the envelopes found
     */
    protected List<JsonNode> awaitMessages(String topic, Map<TopicPartition, Long> from, String marker,
                                           String eventType, int expected) throws Exception {
        List<JsonNode> envelopes = new ArrayList<>();
        for (ConsumerRecord<String, String> record : awaitRecords(topic, from, marker, eventType, expected)) {
            envelopes.add(mapper.readTree(record.value()));
        }
        return envelopes;
    }

    /**
     * Same as {@link #awaitMessages}, but returns the records, so the
     * test can read the key.
     * An extra message that arrives later is not seen.
     * @return the records found
     */
    protected List<ConsumerRecord<String, String>> awaitRecords(String topic, Map<TopicPartition, Long> from,
                                                                String marker, String eventType, int expected)
            throws Exception {
        List<ConsumerRecord<String, String>> found = new ArrayList<>();
        Map<TopicPartition, Long> positions = new HashMap<>();
        try (KafkaConsumer<String, String> consumer = reader()) {
            List<TopicPartition> partitions = partitionsOf(consumer, topic);
            if (partitions.isEmpty()) {
                throw new AssertionError("topic " + topic + " does not exist, expected " + expected + " "
                        + eventType + " for " + marker);
            }
            consumer.assign(partitions);
            for (TopicPartition partition : partitions) {
                consumer.seek(partition, from.getOrDefault(partition, 0L));
            }
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (found.size() < expected && System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (matches(record, marker, eventType)) {
                        found.add(record);
                    }
                }
            }
            partitions.forEach(partition -> positions.put(partition, consumer.position(partition)));
        }
        if (found.size() != expected) {
            throw new AssertionError("expected " + expected + " " + eventType + " for " + marker + " on " + topic
                    + " from offsets " + from + " but found " + found.size() + "; read up to " + positions);
        }
        return found;
    }

    private boolean matches(ConsumerRecord<String, String> record, String marker, String eventType)
            throws Exception {
        if (record.value() == null || !record.value().contains(marker)) {
            return false;
        }
        return eventType == null || eventType.equals(mapper.readTree(record.value()).path("event_type").asText());
    }

    /**
     * Everything the topic holds right now that mentions the marker. It
     * captures the end offsets and reads up to them, waiting for nothing
     * else: absence is proved only as of that moment. A missing topic is
     * empty.
     * @return the envelopes found, in the order of each partition
     */
    protected List<JsonNode> messagesUpToNow(String topic, String marker) throws Exception {
        List<JsonNode> found = new ArrayList<>();
        try (KafkaConsumer<String, String> consumer = reader()) {
            List<TopicPartition> partitions = partitionsOf(consumer, topic);
            if (partitions.isEmpty()) {
                return found;
            }
            consumer.assign(partitions);
            consumer.seekToBeginning(partitions);
            Map<TopicPartition, Long> end = consumer.endOffsets(partitions);
            // Only a guard against a hung broker: the loop ends when the captured end is read.
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (partitions.stream().anyMatch(partition -> consumer.position(partition) < end.get(partition))) {
                if (System.currentTimeMillis() > deadline) {
                    throw new AssertionError("could not read " + topic + " up to its end offsets " + end);
                }
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (matches(record, marker, null)) {
                        found.add(mapper.readTree(record.value()));
                    }
                }
            }
        }
        return found;
    }

    private KafkaConsumer<String, String> reader() {
        // No auto-create: asking for a topic that does not exist must not create it.
        Map<String, Object> config = new HashMap<>();
        config.put(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        config.put(ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID());
        config.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        config.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, false);
        config.put(ConsumerConfig.ALLOW_AUTO_CREATE_TOPICS_CONFIG, false);
        return new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer());
    }

    private static List<TopicPartition> partitionsOf(KafkaConsumer<String, String> consumer, String topic) {
        List<PartitionInfo> partitions = consumer.listTopics(Duration.ofSeconds(ADMIN_TIMEOUT_SECONDS)).get(topic);
        if (partitions == null) {
            return List.of();
        }
        return partitions.stream().map(partition -> new TopicPartition(topic, partition.partition())).toList();
    }

    // ---- waiting by condition ----------------------------------------

    /**
     * Waits until the group confirmed every offset published so far, per
     * partition. As the offset is confirmed after the handler's commit,
     * the database then shows all those messages did. Call it after the
     * last {@link #send}.
     */
    protected void awaitGroupCaughtUp(String topic) throws Exception {
        AtomicReference<String> lastSeen = new AtomicReference<>("the broker has not answered yet");
        try (Admin admin = Admin.create(adminConfig())) {
            waitUntil(() -> "group " + GROUP + " confirmed all the offsets of " + topic + "; last seen: "
                    + lastSeen.get(), () -> groupIsCaughtUp(admin, topic, lastSeen));
        }
    }

    private boolean groupIsCaughtUp(Admin admin, String topic, AtomicReference<String> lastSeen) {
        try {
            Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
            admin.describeTopics(List.of(topic)).allTopicNames().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .get(topic).partitions()
                    .forEach(partition -> latest.put(new TopicPartition(topic, partition.partition()),
                            OffsetSpec.latest()));
            Map<TopicPartition, ListOffsetsResultInfo> ends = admin.listOffsets(latest).all()
                    .get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            Map<TopicPartition, OffsetAndMetadata> confirmed = admin.listConsumerGroupOffsets(GROUP)
                    .partitionsToOffsetAndMetadata().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
            boolean caughtUp = true;
            StringBuilder state = new StringBuilder();
            for (TopicPartition partition : latest.keySet()) {
                long end = ends.get(partition).offset();
                OffsetAndMetadata offset = confirmed.get(partition);
                long done = offset == null ? 0 : offset.offset();
                state.append(partition).append(" confirmed ").append(done).append(" of ").append(end).append("; ");
                caughtUp &= done >= end;
            }
            lastSeen.set(state.toString());
            return caughtUp;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while asking the broker for the group's offsets", e);
        } catch (ExecutionException | TimeoutException e) {
            lastSeen.set(e.toString());
            return false;
        }
    }

    /** Polls until the condition holds or time runs out, saying what failed. */
    protected static void waitUntil(Supplier<String> what, BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(200);
        }
        throw new AssertionError("condition not met within " + TIMEOUT_MILLIS + " ms: " + what.get());
    }

    private static Map<String, Object> adminConfig() {
        return Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    }

    // ---- outbox ------------------------------------------------------

    /**
     * Outbox rows of the account's partition key and event type that the
     * relay has (or has not) marked as published.
     * @param account account whose outbox is read
     * @param eventType event type to count
     * @param published true to count the rows with published_at set
     * @return the number of rows
     */
    protected int outboxRows(Fixture account, String eventType, boolean published) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE partition_key = ? "
                + "AND event_type = ? AND published_at IS " + (published ? "NOT NULL" : "NULL"),
                Integer.class, account.partitionKey(), eventType);
    }

    // ---- metrics -----------------------------------------------------

    /** Messages of challenges.events the listener ended with that result. */
    protected double inbound(String result) {
        return sum(MessagingMetrics.INBOUND_MESSAGES, "topic", CHALLENGES_EVENTS, "result", result);
    }

    /** CHALLENGE_COMPLETED messages registerIfAbsent found processed. */
    protected double duplicates() {
        return sum(MessagingMetrics.INBOUND_DUPLICATE, "event_type", CHALLENGE_COMPLETED);
    }

    /** Messages of challenges.events sent to the DLT, whatever the reason. */
    protected double deadLetters() {
        return sum(MessagingMetrics.DEAD_LETTER, "topic", CHALLENGES_EVENTS);
    }

    /**
     * Deliveries of the topic that the shared listener ended with that result. It counts every attempt, so a
     * malformed message that were retried would add more than one.
     * @param result name of the tag: malformed, failed, handled or ignored
     */
    protected double deliveries(String topic, String result) {
        return sum(MessagingMetrics.INBOUND_MESSAGES, "topic", topic, "result", result);
    }

    /**
     * Current value of a counter, 0 if it was never created. Compare it
     * with a value read right before publishing, never with an absolute
     * number: the registry lives as long as the context.
     */
    protected double sum(String name, String... tags) {
        return registry.find(name).tags(tags).counters().stream().mapToDouble(Counter::count).sum();
    }
}
