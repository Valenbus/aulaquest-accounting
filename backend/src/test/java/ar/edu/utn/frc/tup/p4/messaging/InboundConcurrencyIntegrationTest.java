package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.common.utils.Utils;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El listener comun con varios hilos, contra Kafka real: cada particion la
 * atiende un solo hilo, asi que los mensajes de una misma clave
 * (studentId:courseId) se procesan en el orden en que se publicaron, mientras
 * las cuentas de otras particiones avanzan en paralelo. Usa un grupo de
 * consumidores propio: un contexto cacheado de otro test que entra o sale del
 * grupo del servicio dispararia un rebalanceo, y una particion podria cambiar
 * de hilo o repetir un mensaje en plena prueba.
 */
@TestPropertySource(properties = {
        "accounting.messaging.consumers-enabled=true",
        "accounting.messaging.consumer-group-id=accounting-inbound-concurrency-test"
})
class InboundConcurrencyIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.pruebas.concurrency";
    private static final String PROBE = "CONCURRENCY_PROBE_REQUESTED";
    private static final int PARTITIONS = 3;
    private static final int KEYS_PER_PARTITION = 2;
    private static final int MESSAGES_PER_KEY = 20;
    /** Un poco de trabajo por mensaje, para que los hilos se superpongan. */
    private static final long WORK_MILLIS = 10;

    /** Lo que vio el handler: clave, numero de secuencia e hilo. */
    record Seen(String key, int seq, String thread) {
    }

    /** Topico con tantas particiones como hilos; el auto-create usaria una sola. */
    @TestConfiguration
    static class ConcurrencyProbeConfig {

        @Bean
        NewTopic concurrencyProbeTopic() {
            return new NewTopic(TOPIC, PARTITIONS, (short) 1);
        }

        @Bean
        List<Seen> seenProbes() {
            return new CopyOnWriteArrayList<>();
        }

        @Bean
        InboundEventHandler concurrencyProbeHandler(List<Seen> seenProbes) {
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
                    try {
                        TimeUnit.MILLISECONDS.sleep(WORK_MILLIS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new IllegalStateException(e);
                    }
                    seenProbes.add(new Seen(event.key(), event.payload().path("seq").asInt(),
                            Thread.currentThread().getName()));
                }
            };
        }
    }

    @Autowired
    private List<Seen> seenProbes;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Test
    @DisplayName("El listener comun corre con 3 hilos y lee 10 mensajes por vez")
    void inboundListenerRunsWithThreeThreads() {
        MessageListenerContainer container = listenerRegistry.getListenerContainer("accounting-inbound");

        assertNotNull(container);
        ConcurrentMessageListenerContainer<?, ?> concurrent =
                assertInstanceOf(ConcurrentMessageListenerContainer.class, container);
        assertEquals(3, concurrent.getConcurrency());
        assertEquals("10", container.getContainerProperties().getKafkaConsumerProperties()
                .getProperty(ConsumerConfig.MAX_POLL_RECORDS_CONFIG));
    }

    @Test
    @DisplayName("Cada clave se procesa en orden y las particiones avanzan en hilos distintos")
    void eachKeyKeepsItsOrderWhilePartitionsRunInParallel() throws Exception {
        waitUntilEveryThreadOwnsOnePartition();
        List<String> keys = keysCoveringEveryPartition();
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            // Intercaladas: la primera de cada clave, despues la segunda, y asi.
            for (int seq = 0; seq < MESSAGES_PER_KEY; seq++) {
                for (String key : keys) {
                    producer.send(TestOrganizations.kafkaRecord(TOPIC, key, envelope(seq)));
                }
            }
            producer.flush();
        }

        int expected = keys.size() * MESSAGES_PER_KEY;
        long deadline = System.currentTimeMillis() + 60_000;
        while (seenOf(keys).size() < expected && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(200);
        }
        List<Seen> seen = seenOf(keys);
        assertEquals(expected, seen.size(), "no se procesaron todos los mensajes a tiempo");

        Map<String, List<Integer>> orderByKey = new LinkedHashMap<>();
        for (Seen probe : seen) {
            orderByKey.computeIfAbsent(probe.key(), k -> new ArrayList<>()).add(probe.seq());
        }
        List<Integer> inOrder = new ArrayList<>();
        for (int seq = 0; seq < MESSAGES_PER_KEY; seq++) {
            inOrder.add(seq);
        }
        for (String key : keys) {
            assertEquals(inOrder, orderByKey.get(key), "la clave " + key + " se proceso fuera de orden");
        }

        Map<String, Set<String>> threadsByKey = seen.stream().collect(Collectors.groupingBy(Seen::key,
                Collectors.mapping(Seen::thread, Collectors.toSet())));
        threadsByKey.forEach((key, threads) ->
                assertEquals(1, threads.size(), "la clave " + key + " la atendio mas de un hilo: " + threads));
        Set<String> threads = seen.stream().map(Seen::thread).collect(Collectors.toSet());
        assertTrue(threads.size() > 1, "las particiones tienen que repartirse entre hilos: " + threads);
    }

    /**
     * Espera a que los 3 consumidores del grupo esten adentro, cada uno con una particion del topico.
     * Mientras se suman uno por uno hay rebalanceos: publicar antes deja que una particion cambie de
     * hilo a mitad de la prueba, o que un solo hilo procese todo antes de que lleguen los demas (#376).
     */
    private void waitUntilEveryThreadOwnsOnePartition() throws InterruptedException {
        ConcurrentMessageListenerContainer<?, ?> container = assertInstanceOf(
                ConcurrentMessageListenerContainer.class, listenerRegistry.getListenerContainer("accounting-inbound"));
        long deadline = System.currentTimeMillis() + 60_000;
        List<Set<Integer>> owned = ownedPartitions(container);
        while (!eachOwnsOne(owned) && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(200);
            owned = ownedPartitions(container);
        }
        assertTrue(eachOwnsOne(owned), "los hilos no recibieron una particion cada uno a tiempo: " + owned);
    }

    /** Particiones del topico de la prueba que tiene cada hilo, uno por consumidor del grupo. */
    private static List<Set<Integer>> ownedPartitions(ConcurrentMessageListenerContainer<?, ?> container) {
        return container.getContainers().stream()
                .map(child -> {
                    Collection<TopicPartition> assigned = child.getAssignedPartitions();
                    return assigned == null ? Set.<Integer>of() : assigned.stream()
                            .filter(partition -> TOPIC.equals(partition.topic()))
                            .map(TopicPartition::partition)
                            .collect(Collectors.toSet());
                })
                .toList();
    }

    private static boolean eachOwnsOne(List<Set<Integer>> owned) {
        return owned.size() == PARTITIONS && owned.stream().allMatch(partitions -> partitions.size() == 1)
                && owned.stream().flatMap(Set::stream).distinct().count() == PARTITIONS;
    }

    private List<Seen> seenOf(List<String> keys) {
        return seenProbes.stream().filter(probe -> keys.contains(probe.key())).toList();
    }

    private static String envelope(int seq) {
        String eventId = UUID.randomUUID().toString();
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"" + PROBE + "\",\"event_version\":1"
                + ",\"timestamp\":\"2026-10-21T20:00:00Z\",\"producer\":\"tema-09-market-service\","
                + "\"payload\":{\"seq\":" + seq + "}}";
    }

    /** Claves studentId:courseId que caen en cada particion, con el particionador por clave de Kafka. */
    // Publishing before the group settles lets a partition move to a thread
    // that joins late, mid-test: the same key would then show two threads.
    private void awaitOneProbePartitionPerThread() throws InterruptedException {
        ConcurrentMessageListenerContainer<?, ?> container = assertInstanceOf(
                ConcurrentMessageListenerContainer.class, listenerRegistry.getListenerContainer("accounting-inbound"));
        long deadline = System.currentTimeMillis() + 60_000;
        while (!eachThreadOwnsOneProbePartition(container) && System.currentTimeMillis() < deadline) {
            TimeUnit.MILLISECONDS.sleep(200);
        }
        assertTrue(eachThreadOwnsOneProbePartition(container), "el grupo no repartio las particiones a tiempo");
    }

    private static boolean eachThreadOwnsOneProbePartition(ConcurrentMessageListenerContainer<?, ?> container) {
        int owners = 0;
        for (MessageListenerContainer child : container.getContainers()) {
            Collection<TopicPartition> assigned = child.getAssignedPartitions();
            long probes = assigned == null ? 0 : assigned.stream().filter(p -> TOPIC.equals(p.topic())).count();
            if (probes == 1) {
                owners++;
            }
        }
        return owners == PARTITIONS;
    }

    private static List<String> keysCoveringEveryPartition() {
        Map<Integer, List<String>> byPartition = new HashMap<>();
        String course = UUID.randomUUID().toString();
        while (byPartition.values().stream().mapToInt(List::size).sum() < PARTITIONS * KEYS_PER_PARTITION) {
            String key = UUID.randomUUID() + ":" + course;
            int partition = Utils.toPositive(Utils.murmur2(key.getBytes(StandardCharsets.UTF_8))) % PARTITIONS;
            List<String> keys = byPartition.computeIfAbsent(partition, p -> new ArrayList<>());
            if (keys.size() < KEYS_PER_PARTITION) {
                keys.add(key);
            }
        }
        return byPartition.values().stream().flatMap(List::stream).toList();
    }
}
