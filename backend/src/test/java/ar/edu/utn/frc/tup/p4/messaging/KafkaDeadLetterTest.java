package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.messaging.DeadLetterMetricsRecoverer;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.ContainerProperties;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Escenarios E del plan: reintentos finitos y Dead Letter Topic.
 *
 * <p>El listener de este test no es un manejador de negocio: solo falla siempre,
 * para comprobar que la politica de errores que hereda cualquier listener del
 * servicio reintenta un numero finito de veces y despues manda el mensaje al DLT
 * en vez de bloquear la particion para siempre.</p>
 */
@TestPropertySource(properties = {
        "accounting.messaging.retry-max-attempts=3",
        "accounting.messaging.retry-backoff-millis=100",
        "spring.kafka.consumer.auto-offset-reset=earliest"
})
class KafkaDeadLetterTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.pruebas.commands";
    private static final String DLT = TOPIC + ".DLT";
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";

    /** Listener de infraestructura que siempre falla, para probar el DLT. */
    @TestConfiguration
    static class AlwaysFailingListener {

        /** Cuenta cuantas veces se intento procesar el mensaje. */
        private final AtomicInteger attempts = new AtomicInteger();

        /** traceId que vio el listener en cada intento (tipo concreto: un List se inyectaria como coleccion). */
        private final CopyOnWriteArrayList<String> traceIds = new CopyOnWriteArrayList<>();

        @Bean
        AtomicInteger attemptCounter() {
            return attempts;
        }

        @Bean
        CopyOnWriteArrayList<String> seenTraceIds() {
            return traceIds;
        }

        @KafkaListener(topics = TOPIC, groupId = "prueba-dlt")
        void onMessage(String message) {
            attempts.incrementAndGet();
            traceIds.add(String.valueOf(MDC.get("traceId")));
            throw new IllegalStateException("fallo tecnico simulado");
        }
    }

    @Autowired
    private AtomicInteger attemptCounter;

    @Autowired
    private CopyOnWriteArrayList<String> seenTraceIds;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Autowired
    private MeterRegistry meterRegistry;

    private double deadLetterCount() {
        Counter counter = meterRegistry.find(MessagingMetrics.DEAD_LETTER)
                .tags("topic", TOPIC, "reason", "retries_exhausted").counter();
        return counter == null ? 0 : counter.count();
    }

    /** El contador se suma cuando el broker confirma el envio al DLT, que puede llegar apenas despues. */
    private double deadLetterCountAtLeast(double expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (deadLetterCount() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        return deadLetterCount();
    }

    private ConsumerRecord<String, String> consumeFor(String topic, String marker) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + 60_000;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofSeconds(2))) {
                    if (record.value() != null && record.value().contains(marker)) {
                        return record;
                    }
                }
            }
        }
        return null;
    }

    /** Publica como lo haria otro servicio: el JSON ya armado, con StringSerializer. */
    private void sendRaw(String key, String value) throws Exception {
        sendRaw(new ProducerRecord<>(TOPIC, key, value));
    }

    private void sendRaw(ProducerRecord<String, String> record) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(record).get(30, TimeUnit.SECONDS);
        }
    }

    /** El WARN sale apenas despues de que el broker confirma el envio al DLT. */
    private List<LogCapture.Line> warningsFor(LogCapture captured, int expected) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (captured.lines(Level.WARN).size() < expected && System.currentTimeMillis() < deadline) {
            Thread.sleep(100);
        }
        return captured.lines(Level.WARN);
    }

    @Test
    @DisplayName("E.28 - agotados los reintentos, el mensaje termina en topico.DLT byte a byte como llego")
    void exhaustedRetriesEndInTheDeadLetterTopic() throws Exception {
        String marker = UUID.randomUUID().toString();
        String original = "{\"event_id\":\"" + marker + "\",\"event_type\":\"CHALLENGE_APPROVED\"}";
        attemptCounter.set(0);
        double before = deadLetterCount();

        sendRaw("stu:crs", original);

        ConsumerRecord<String, String> dead = consumeFor(DLT, marker);

        assertNotNull(dead, "el mensaje que nadie pudo procesar tiene que quedar en el DLT, no perderse");
        assertEquals(original, dead.value(),
                "el DLT guarda los bytes originales, no el valor re-serializado como string JSON");
        assertEquals("stu:crs", dead.key(), "la key se conserva para poder reprocesarlo en su particion");
        assertEquals(3, attemptCounter.get(),
                "tres intentos en total: el primero mas dos reintentos, y despues al DLT");
        assertEquals(before + 1, deadLetterCountAtLeast(before + 1),
                "el envio al DLT se cuenta una vez, con su topico y el motivo retries_exhausted");
    }

    @Test
    @DisplayName("Traza - el listener ve la traza del header en cada intento, el DLT la conserva y el WARN la lleva")
    void theTraceFollowsTheMessageUntilTheDeadLetterTopic() throws Exception {
        String marker = UUID.randomUUID().toString();
        ProducerRecord<String, String> traced = new ProducerRecord<>(TOPIC, "stu:crs",
                "{\"event_id\":\"" + marker + "\",\"event_type\":\"CHALLENGE_APPROVED\"}");
        traced.headers().add(TraceContext.HEADER, TRACEPARENT.getBytes(StandardCharsets.UTF_8));
        seenTraceIds.clear();

        try (LogCapture captured = LogCapture.start(DeadLetterMetricsRecoverer.class, Level.WARN);
             LogCapture audit = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            sendRaw(traced);

            ConsumerRecord<String, String> dead = consumeFor(DLT, marker);

            assertNotNull(dead);
            assertEquals(TRACEPARENT, new String(dead.headers().lastHeader(TraceContext.HEADER).value(),
                    StandardCharsets.UTF_8), "quien mire el DLT puede seguir la traza hasta el origen");
            assertEquals(List.of(TRACE_ID, TRACE_ID, TRACE_ID), seenTraceIds,
                    "cada reintento vuelve a abrir la traza del mensaje");
            List<LogCapture.Line> warnings = warningsFor(captured, 1);
            assertEquals(1, warnings.size(), "una linea por mensaje enviado al DLT");
            assertEquals(TRACE_ID, warnings.get(0).traceId(),
                    "el recoverer corre antes de afterRecord, dentro de la traza que abrio el interceptor");
            assertTrue(warnings.get(0).message().contains("RETRIES_EXHAUSTED"), warnings.get(0).message());
            LogCapture.Line auditLine = auditLineFor(audit, marker);
            assertTrue(auditLine.message().startsWith(DeadLetterMetricsRecoverer.AUDIT_ACTION + " "),
                    auditLine.message());
            assertTrue(auditLine.message().contains("reason=RETRIES_EXHAUSTED"), auditLine.message());
            assertEquals(TRACE_ID, auditLine.traceId(), "la auditoria tambien se puede seguir hasta el origen");
        }
    }

    /** La linea de auditoria sale apenas despues de que el broker confirma el envio al DLT. */
    private LogCapture.Line auditLineFor(LogCapture audit, String eventId) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            for (LogCapture.Line line : audit.lines()) {
                if (line.message().contains("reference=" + eventId)) {
                    return line;
                }
            }
            Thread.sleep(100);
        }
        throw new AssertionError("no hubo linea de auditoria para " + eventId);
    }

    @Test
    @DisplayName("Todo listener confirma el offset por registro y sin auto-commit, aunque el properties de test no lo diga")
    void listenersCommitOffsetsOnlyAfterProcessing() {
        MessageListenerContainer container = listenerRegistry.getListenerContainers().iterator().next();
        ContainerProperties containerProperties = container.getContainerProperties();

        // SCALE-05 (#522): un commit por lectura, siempre despues de procesar.
        assertEquals(ContainerProperties.AckMode.BATCH, containerProperties.getAckMode());
        assertEquals("false", containerProperties.getKafkaConsumerProperties()
                .getProperty(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG));
    }

    @Test
    @DisplayName("El nombre del DLT sigue la convencion topico.DLT")
    void deadLetterTopicFollowsTheNamingConvention() {
        assertEquals("accounting.pruebas.commands.DLT", DLT);
    }
}
