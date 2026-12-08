package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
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
import org.apache.kafka.common.header.Header;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * B18: a courses.events rejection that retrying never changes goes to the DLT on the first attempt and is counted as
 * {@code rejected}, not as {@code retries_exhausted}. Same properties and double as
 * {@code CoursesEventsMalformedKafkaIntegrationTest}, so both share one Spring context.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "app.lives.writer.enabled=true",
        "accounting.messaging.retry-max-attempts=2",
        "accounting.messaging.retry-backoff-millis=100"
})
class CoursesEventsRejectionKafkaIntegrationTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "courses.events";
    private static final String DLT = TOPIC + ".DLT";
    private static final long TIMEOUT_MILLIS = 60_000;

    /** Courses is not running here: its PAR-12 answer per cohort is stubbed. */
    @MockitoBean
    private LifeParametersProvider parameters;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private MeterRegistry registry;

    @BeforeEach
    void coursesAnswersTheDefaultLives() {
        when(parameters.freshForCohort(anyString())).thenReturn(new LifeParameters(1, 3, 3));
    }

    @Test
    @DisplayName("Una matricula a una cohorte archivada va al DLT al primer intento y se cuenta como rechazo")
    void anEnrollmentToAnArchivedCohortIsRejectedOnTheFirstAttempt() throws Exception {
        String cohort = UUID.randomUUID().toString();
        String student = UUID.randomUUID().toString();
        archive(cohort);
        double rejectedBefore = rejected();

        String eventId = UUID.randomUUID().toString();
        send(cohort, """
                {"event_id": "%s", "event_type": "STUDENT_ENROLLED", "event_version": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "courses",
                 "payload": {"enrollment_id": "%s", "course_cohort_id": "%s", "student_id": "%s",
                 "validation_type": "ROSTER_VALIDATED", "enrolled_at": "2026-10-30T12:00:00Z"}}
                """.formatted(eventId, UUID.randomUUID(), cohort, student));

        ConsumerRecord<String, String> dead = consumeFor(eventId);
        assertNotNull(dead, "the rejected enrollment is kept in the DLT");
        assertEquals(rejectedBefore + 1, rejected(), "counted as a rejection, not as retries_exhausted");
        // Each attempt of a new account asks Courses for its PAR-12: one call is one attempt.
        verify(parameters, times(1)).freshForCohort(cohort);
        assertEquals(0, accounts(student));
        assertTrue(exceptionMessage(dead).contains("archivada"),
                "the DLT says in plain words what happened: " + exceptionMessage(dead));
    }

    @Test
    @DisplayName("La baja de una cuenta que no existe va al DLT al primer intento y se cuenta como rechazo")
    void anUnenrollmentOfAMissingAccountIsRejectedOnTheFirstAttempt() throws Exception {
        String cohort = UUID.randomUUID().toString();
        double rejectedBefore = rejected();

        String eventId = UUID.randomUUID().toString();
        send(cohort, """
                {"event_id": "%s", "event_type": "STUDENT_UNENROLLED", "event_version": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "courses",
                 "payload": {"enrollment_id": "%s", "course_cohort_id": "%s", "student_id": "%s",
                 "unenrolled_at": "2026-10-30T12:00:00Z"}}
                """.formatted(eventId, UUID.randomUUID(), cohort, UUID.randomUUID()));

        ConsumerRecord<String, String> dead = consumeFor(eventId);
        assertNotNull(dead, "the rejected unenrollment is kept in the DLT");
        assertEquals(rejectedBefore + 1, rejected(), "counted as a rejection, not as retries_exhausted");
        assertTrue(exceptionMessage(dead).contains("no hay cuenta"),
                "the DLT says in plain words what happened: " + exceptionMessage(dead));
    }

    private void archive(String cohort) throws Exception {
        send(cohort, """
                {"event_id": "%s", "event_type": "COURSE_COHORT_ARCHIVED", "event_version": 1,
                 "timestamp": "2026-10-30T12:00:00Z", "producer": "courses",
                 "payload": {"course_cohort_id": "%s", "archived_at": "2026-10-30T12:00:00Z"}}
                """.formatted(UUID.randomUUID(), cohort));
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            Integer closed = jdbc.queryForObject("SELECT COUNT(*) FROM cohort_archive_jobs "
                    + "WHERE course_cohort_id = ? AND status <> 'OPEN'", Integer.class, cohort);
            if (closed != null && closed > 0) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(200);
        }
        throw new AssertionError("the cohort " + cohort + " was not archived in time");
    }

    private double rejected() {
        Counter counter = registry.find("accounting.messaging.dlt").tags("topic", TOPIC, "reason", "rejected")
                .counter();
        return counter == null ? 0 : counter.count();
    }

    private int accounts(String student) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE student_id = ?", Integer.class,
                student);
    }

    private static String exceptionMessage(ConsumerRecord<String, String> record) {
        Header header = record.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        return header == null ? "" : new String(header.value(), StandardCharsets.UTF_8);
    }

    private static void send(String key, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(TestOrganizations.kafkaRecord(TOPIC, key, json)).get(30, TimeUnit.SECONDS);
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
