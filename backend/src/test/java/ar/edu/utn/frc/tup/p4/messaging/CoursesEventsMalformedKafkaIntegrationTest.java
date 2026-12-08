package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * courses.events over a real broker for what {@code CoursesEventsListenerIntegrationTest} does not send
 * (docs/test-plans/01 ACC-09 and 10 MSG-05): an enrollment without organization and an envelope in camelCase go to
 * the DLT and open no account. Same properties and double as that class, so both share one Spring context.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "app.lives.writer.enabled=true",
        "accounting.messaging.retry-max-attempts=2",
        "accounting.messaging.retry-backoff-millis=100"
})
class CoursesEventsMalformedKafkaIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "courses.events";
    private static final String DLT = TOPIC + ".DLT";
    private static final long TIMEOUT_MILLIS = 60_000;

    /** Courses is not running here: its PAR-12 answer per cohort is stubbed. */
    @MockitoBean
    private LifeParametersProvider parameters;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void coursesAnswersTheDefaultLives() {
        when(parameters.freshForCohort(anyString())).thenReturn(new LifeParameters(1, 3, 3));
    }

    // ACC-09: no header and no field in the envelope.
    @Test
    void anEnrollmentWithoutOrganizationGoesToTheDltAndOpensNoAccount() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();

        send(cohort, """
                {"event_id": "%s", "event_type": "STUDENT_ENROLLED", "event_version": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "courses",
                 "payload": {"enrollment_id": "%s", "course_cohort_id": "%s", "student_id": "%s",
                 "validation_type": "ROSTER_VALIDATED", "enrolled_at": "2026-10-30T12:00:00Z"}}
                """.formatted(eventId, UUID.randomUUID(), cohort, student));

        assertNotNull(consumeFor(eventId), "the enrollment is not lost");
        assertEquals(0, accounts(student));
    }

    // MSG-05 on the topic with its own listener.
    @Test
    void anEnvelopeInCamelCaseGoesToTheDltAndOpensNoAccount() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();

        send(cohort, """
                {"eventId": "%s", "eventType": "STUDENT_ENROLLED", "eventVersion": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "courses",
                 "payload": {"enrollmentId": "%s", "courseCohortId": "%s", "studentId": "%s",
                 "validationType": "ROSTER_VALIDATED", "enrolledAt": "2026-10-30T12:00:00Z"}}
                """.formatted(eventId, UUID.randomUUID(), cohort, student));

        assertNotNull(consumeFor(eventId), "a malformed message is not lost");
        assertEquals(0, accounts(student));
    }

    private int accounts(String student) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE student_id = ?", Integer.class,
                student);
    }

    /** Publishes without the organization_id header. */
    private static void send(String key, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(new ProducerRecord<>(TOPIC, key, json)).get(30, TimeUnit.SECONDS);
        }
    }

    private static ConsumerRecord<String, String> consumeFor(String marker) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(DLT));
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
            while (System.currentTimeMillis() < deadline) {
                for (ConsumerRecord<String, String> record : consumer.poll(Duration.ofMillis(500))) {
                    if (record.value() != null && record.value().contains(marker)) {
                        return record;
                    }
                }
            }
        }
        return null;
    }
}
