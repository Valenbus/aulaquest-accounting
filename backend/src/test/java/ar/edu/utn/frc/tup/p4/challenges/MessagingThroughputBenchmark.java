package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.admin.OffsetSpec;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Medicion de la mensajeria bajo carga, contra el MySQL y un Kafka propio de
 * Testcontainers, con topicos de 3 particiones como los de .compose. No es un
 * test del build: el nombre no termina en Test. A mano:
 *
 * <pre>./mvnw test -Dtest=MessagingThroughputBenchmark -Djacoco.skip=true</pre>
 *
 * <ul>
 *   <li><b>Cierres de desafio:</b> miles de CHALLENGE_COMPLETED aprobados
 *   (credito de monedas, sin vida en juego) publicados de golpe en
 *   challenges.events, consumidos por el listener comun real con 1 y con 3
 *   hilos. Se mide desde el primer envio hasta que el grupo confirma todos
 *   los offsets, que pasa recien despues del commit de cada cierre.</li>
 *   <li><b>Relay del outbox:</b> las filas que dejan esos cierres
 *   (BALANCE_CREDITED y LIQUIDATION_APPLIED) se publican llamando al relay
 *   en un ciclo, sin la espera de relay-fixed-delay entre corridas, con
 *   lotes de 100 (el default) y de 500.</li>
 * </ul>
 *
 * <p>El relay automatico esta apagado (scheduling-enabled=false), asi el
 * consumo y la publicacion se miden por separado. El resultado va a
 * target/benchmark/messaging-throughput.txt y se resume en
 * docs/observability/metrics.md, seccion "Mensajeria bajo carga".</p>
 */
@TestPropertySource(properties = {
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.consumer-group-id=" + MessagingThroughputBenchmark.GROUP,
        "accounting.messaging.scheduling-enabled=false"
})
class MessagingThroughputBenchmark extends AbstractChallengeFlowMySqlIntegrationTest {

    /** Grupo propio: otro contexto con consumidores en el mismo grupo se llevaria particiones. */
    static final String GROUP = "tema-08-benchmark-messaging";
    private static final Path RESULTS = Path.of("target", "benchmark", "messaging-throughput.txt");
    private static final String LISTENER_ID = "accounting-challenges";
    private static final int PARTITIONS = 3;
    private static final int ACCOUNTS = Integer.getInteger("benchmark.accounts", 200);
    private static final int CLOSURES_PER_ACCOUNT = Integer.getInteger("benchmark.closuresPerAccount", 5);
    private static final int[] THREADS = {1, 3};
    private static final int[] RELAY_BATCHES = {100, 500};
    private static final long TIMEOUT_MILLIS = 600_000;
    private static final long ADMIN_TIMEOUT_SECONDS = 30;
    private static final int SEND_WARMUP = 50;
    private static final int SEND_MESSAGES = 500;

    private static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.0"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "true");

    static {
        KAFKA.start();
        createTopics();
    }

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private MessagingProperties messagingProperties;

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry properties) {
        properties.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }

    @Test
    void measureClosuresAndOutboxRelay() throws Exception {
        write(Instant.now() + " os=" + System.getProperty("os.name") + " cpus="
                + Runtime.getRuntime().availableProcessors() + " java=" + System.getProperty("java.version")
                + " accounts=" + ACCOUNTS + " closures/account=" + CLOSURES_PER_ACCOUNT
                + " partitions=" + PARTITIONS);
        for (int threads : THREADS) {
            measureClosures(threads);
            for (int batch : RELAY_BATCHES) {
                measureRelay(batch);
            }
        }
        measureBrokerAcknowledgement();
    }

    /**
     * Cuanto del costo por evento del relay es la espera de la confirmacion
     * del broker: el mismo KafkaTemplate del relay (acks=all, idempotente),
     * uno por uno esperando cada confirmacion, contra todos de una y una sola
     * espera al final. Lo que sobra del costo del relay es la base (leer la
     * pagina y marcar published_at en su propia transaccion).
     */
    private void measureBrokerAcknowledgement() throws Exception {
        String topic = "accounting.benchmark.ack";
        String value = "x".repeat(400);
        for (int i = 0; i < SEND_WARMUP; i++) {
            kafkaTemplate.send(topic, "warmup", value).get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        long start = System.nanoTime();
        for (int i = 0; i < SEND_MESSAGES; i++) {
            kafkaTemplate.send(topic, "key-" + i % PARTITIONS, value).get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        }
        long oneByOne = System.nanoTime() - start;
        List<CompletableFuture<?>> pending = new ArrayList<>();
        start = System.nanoTime();
        for (int i = 0; i < SEND_MESSAGES; i++) {
            pending.add(kafkaTemplate.send(topic, "key-" + i % PARTITIONS, value));
        }
        CompletableFuture.allOf(pending.toArray(CompletableFuture[]::new)).get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        long together = System.nanoTime() - start;
        write("broker ack: messages=" + SEND_MESSAGES
                + " one_by_one=" + millis(oneByOne) + " ms (" + String.format("%.2f", oneByOne / 1e6 / SEND_MESSAGES)
                + " ms each)"
                + " all_then_wait=" + millis(together) + " ms (" + String.format("%.2f", together / 1e6 / SEND_MESSAGES)
                + " ms each)");
    }

    // ---- cierres de desafio ------------------------------------------------------------------

    private void measureClosures(int threads) throws Exception {
        restartListenerWith(threads);
        // Calentamiento: asegura que el grupo ya tenga asignadas las particiones antes de medir.
        send(closuresFor(accounts(PARTITIONS * 2), 1));
        awaitGroupCaughtUp();

        List<Fixture> accounts = accounts(ACCOUNTS);
        List<ProducerRecord<String, String>> closures = closuresFor(accounts, CLOSURES_PER_ACCOUNT);
        long start = System.nanoTime();
        send(closures);
        long published = System.nanoTime();
        awaitGroupCaughtUp();
        long consumed = System.nanoTime();

        assertEquals(closures.size(), challengeCredits(accounts), "cada cierre aprobado acredita una vez");
        double seconds = (consumed - start) / 1e9;
        write("closures: threads=" + threads + " messages=" + closures.size()
                + " publish=" + millis(published - start) + " ms"
                + " consume_total=" + millis(consumed - start) + " ms"
                + " throughput=" + Math.round(closures.size() / seconds) + " msg/s"
                + " per_message=" + String.format("%.1f", (consumed - start) / 1e6 / closures.size()) + " ms");
    }

    private void restartListenerWith(int threads) {
        ConcurrentMessageListenerContainer<?, ?> container =
                (ConcurrentMessageListenerContainer<?, ?>) listenerRegistry.getListenerContainer(LISTENER_ID);
        container.stop();
        container.setConcurrency(threads);
        container.start();
    }

    private List<Fixture> accounts(int count) {
        List<Fixture> accounts = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            accounts.add(account(INITIAL_LIVES));
        }
        return accounts;
    }

    /** Cierres aprobados de NORMAL sin reserva previa: acreditan monedas y no tocan la vida. */
    private List<ProducerRecord<String, String>> closuresFor(List<Fixture> accounts, int perAccount) {
        List<ProducerRecord<String, String>> records = new ArrayList<>();
        for (int round = 0; round < perAccount; round++) {
            for (Fixture account : accounts) {
                String eventId = trackEvent(UUID.randomUUID().toString());
                String payload = completed(account, UUID.randomUUID().toString(), "APPROVED", "10", null);
                records.add(new ProducerRecord<>(CHALLENGES_EVENTS, account.partitionKey(), """
                        {"event_id": "%s", "event_type": "CHALLENGE_COMPLETED", "event_version": 1,
                         "timestamp": "2026-10-21T12:00:00Z", "producer": "%s", "payload": %s}
                        """.formatted(eventId, MOTOR, payload)));
            }
        }
        return records;
    }

    private static void send(List<ProducerRecord<String, String>> records) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ProducerConfig.LINGER_MS_CONFIG, 5);
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            for (ProducerRecord<String, String> record : records) {
                producer.send(record);
            }
            producer.flush();
        }
    }

    private int challengeCredits(List<Fixture> accounts) {
        String ids = String.join(",", Collections.nCopies(accounts.size(), "?"));
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE movement_type = "
                + "'CHALLENGE_CREDIT' AND account_id IN (" + ids + ")", Integer.class,
                accounts.stream().map(account -> account.id().toString()).toArray());
        return count == null ? 0 : count;
    }

    /** El grupo confirmo todos los offsets de challenges.events: cada cierre ya hizo commit. */
    private static void awaitGroupCaughtUp() throws Exception {
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        try (Admin admin = Admin.create(adminConfig())) {
            Map<TopicPartition, OffsetSpec> latest = new HashMap<>();
            for (int partition = 0; partition < PARTITIONS; partition++) {
                latest.put(new TopicPartition(CHALLENGES_EVENTS, partition), OffsetSpec.latest());
            }
            Map<TopicPartition, Long> ends = new HashMap<>();
            admin.listOffsets(latest).all().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                    .forEach((partition, info) -> ends.put(partition, info.offset()));
            while (System.currentTimeMillis() < deadline) {
                Map<TopicPartition, OffsetAndMetadata> confirmed = admin.listConsumerGroupOffsets(GROUP)
                        .partitionsToOffsetAndMetadata().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
                boolean caughtUp = ends.entrySet().stream().allMatch(end -> {
                    OffsetAndMetadata offset = confirmed.get(end.getKey());
                    return (offset == null ? 0 : offset.offset()) >= end.getValue();
                });
                if (caughtUp) {
                    return;
                }
                TimeUnit.MILLISECONDS.sleep(50);
            }
        }
        throw new AssertionError("the group did not catch up within " + TIMEOUT_MILLIS + " ms");
    }

    // ---- relay del outbox --------------------------------------------------------------------

    private void measureRelay(int batch) throws IOException {
        int pending = pendingOutboxRows();
        if (pending == 0) {
            write("relay: batch=" + batch + " nothing pending");
            return;
        }
        int originalBatch = messagingProperties.getRelayBatchSize();
        messagingProperties.setRelayBatchSize(batch);
        try {
            // Mitad de lo pendiente con cada tamano de lote, asi los dos miden filas del mismo tipo.
            int target = batch == RELAY_BATCHES[0] ? pending / 2 : pending;
            int published = 0;
            int runs = 0;
            long start = System.nanoTime();
            while (published < target) {
                int run = relay.publishPending();
                if (run == 0) {
                    break;
                }
                published += run;
                runs++;
            }
            long elapsed = System.nanoTime() - start;
            double perRunMillis = elapsed / 1e6 / Math.max(1, runs);
            long withDelay = Math.round(batch / ((perRunMillis + messagingProperties.getRelayFixedDelay()) / 1000.0));
            write("relay: batch=" + batch + " published=" + published + " runs=" + runs
                    + " total=" + millis(elapsed) + " ms"
                    + " throughput_without_delay=" + Math.round(published / (elapsed / 1e9)) + " events/s"
                    + " per_event=" + String.format("%.2f", elapsed / 1e6 / Math.max(1, published)) + " ms"
                    + " per_run=" + Math.round(perRunMillis) + " ms"
                    + " with_fixed_delay(" + messagingProperties.getRelayFixedDelay() + " ms)~" + withDelay
                    + " events/s");
        } finally {
            messagingProperties.setRelayBatchSize(originalBatch);
        }
    }

    private int pendingOutboxRows() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE published_at IS NULL",
                Integer.class);
        return count == null ? 0 : count;
    }

    // ---- topicos y salida --------------------------------------------------------------------

    private static void createTopics() {
        List<NewTopic> topics = new ArrayList<>();
        for (String topic : List.of(CHALLENGES_EVENTS, ACCOUNTING_EVENTS, MARKET_EVENTS)) {
            topics.add(new NewTopic(topic, PARTITIONS, (short) 1));
            topics.add(new NewTopic(topic + ".DLT", PARTITIONS, (short) 1));
        }
        try (Admin admin = Admin.create(adminConfig())) {
            admin.createTopics(topics).all().get(ADMIN_TIMEOUT_SECONDS, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while creating the benchmark topics", e);
        } catch (ExecutionException | TimeoutException e) {
            throw new IllegalStateException("could not create the benchmark topics", e);
        }
    }

    private static Map<String, Object> adminConfig() {
        return Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
    }

    private static long millis(long nanos) {
        return Math.round(nanos / 1e6);
    }

    private static void write(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
