package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * STUDENT_ENROLLED from Courses travels through a real broker into a real account on MySQL,
 * with the initial lives of the cohort PAR-12 (Courses, mocked here) and its INITIAL_CREDIT entry.
 * <p>No holds or inventory port is provided: creation must work without them (persons 4, 5, 6).
 * The event claim is the real ProcessedEventClaimAdapter.
 */
@TestPropertySource(properties = {
        "app.accounts.lifecycle-enabled=true",
        "app.lives.writer.enabled=true",
        "accounting.messaging.retry-max-attempts=2",
        "accounting.messaging.retry-backoff-millis=100",
        // Same 2 attempts as the fixed wait, for a Courses outage (no PAR-12).
        "accounting.messaging.dependency-retry-initial-millis=100",
        "accounting.messaging.dependency-retry-multiplier=1.0",
        "accounting.messaging.dependency-retry-max-elapsed-millis=100"
})
class CoursesEventsListenerIntegrationTest extends AbstractKafkaIntegrationTest {
    private static final String TOPIC = "courses.events";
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

    @Test
    @DisplayName("Una matricula abre la cuenta con las vidas iniciales de la cohorte en Cursos y su INITIAL_CREDIT")
    void enrollmentOpensAccountWithCohortLives() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        String enrollment = UUID.randomUUID().toString();
        when(parameters.freshForCohort(cohort)).thenReturn(new LifeParameters(5, 4, 6));

        send(cohort, enrolled(UUID.randomUUID().toString(), student, cohort, enrollment));

        waitUntil(() -> accounts(student, cohort) == 1);
        Map<String, Object> account = jdbc.queryForMap("SELECT id, enrollment_id, current_lives, is_active "
                + "FROM student_accounts WHERE student_id = ? AND course_cohort_id = ?", student, cohort);
        assertEquals(enrollment, account.get("enrollment_id"));
        assertEquals(4, ((Number) account.get("current_lives")).intValue());
        assertEquals(1, initialCredits(account.get("id").toString(), 4));
    }

    @Test
    @DisplayName("El PAR-12 se le pide a Cursos sin ninguna transaccion abierta: nada queda bloqueado mientras responde")
    void coursesIsAskedWithoutAnOpenTransaction() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        java.util.concurrent.atomic.AtomicReference<Boolean> inTransaction =
                new java.util.concurrent.atomic.AtomicReference<>();
        when(parameters.freshForCohort(cohort)).thenAnswer(invocation -> {
            inTransaction.set(org.springframework.transaction.support.TransactionSynchronizationManager
                    .isActualTransactionActive());
            return new LifeParameters(1, 3, 3);
        });

        send(cohort, enrolled(UUID.randomUUID().toString(), student, cohort, UUID.randomUUID().toString()));

        waitUntil(() -> accounts(student, cohort) == 1);
        assertEquals(Boolean.FALSE, inTransaction.get(), "the GET to Courses runs before the enrollment transaction");
    }

    @Test
    @DisplayName("Si Cursos no responde el PAR-12, no se abre la cuenta y la matricula termina en el DLT")
    void enrollmentWithoutCoursesParametersEndsInDeadLetterTopic() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        when(parameters.freshForCohort(cohort)).thenThrow(new LifeParametersUnavailableException());

        send(cohort, enrolled(eventId, student, cohort, UUID.randomUUID().toString()));

        assertNotNull(consumeFor(TOPIC + ".DLT", eventId), "sin PAR-12 de Cursos el alta no se pierde");
        assertEquals(0, accounts(student, cohort), "no hay cuenta sin vidas iniciales");
        assertEquals(false, processed(eventId), "el rollback deshace tambien el claim del alta");
    }

    @Test
    @DisplayName("La misma matricula entregada dos veces deja una sola cuenta y un solo INITIAL_CREDIT")
    void redeliveryDoesNotDuplicate() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        String enrollment = UUID.randomUUID().toString();
        String firstEventId = UUID.randomUUID().toString();
        String republishedEventId = UUID.randomUUID().toString();

        send(cohort, enrolled(firstEventId, student, cohort, enrollment));
        send(cohort, enrolled(firstEventId, student, cohort, enrollment));
        // Cursos republica con otro eventId: enroll() lo reconoce por el enrollmentId.
        send(cohort, enrolled(republishedEventId, student, cohort, enrollment));
        waitUntil(() -> processed(republishedEventId));

        assertEquals(1, accounts(student, cohort));
        String accountId = jdbc.queryForObject("SELECT id FROM student_accounts WHERE student_id = ? "
                + "AND course_cohort_id = ?", String.class, student, cohort);
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ? "
                + "AND movement_type = 'INITIAL_CREDIT'", Integer.class, accountId));
    }

    @Test
    @DisplayName("Un evento de profesor del topico compartido no abre cuentas ni deja registro")
    void otherCourseEventsAreIgnored() throws Exception {
        String cohort = UUID.randomUUID().toString();
        String ignored = UUID.randomUUID().toString();
        String marker = UUID.randomUUID().toString();
        String student = UUID.randomUUID().toString();

        send(cohort, "{\"event_id\":\"" + ignored + "\",\"event_type\":\"PROFESSOR_ASSIGNED\",\"event_version\":1,"
                + "\"producer\":\"tema-02-cursos-matricula\",\"payload\":{\"course_cohort_id\":\"" + cohort + "\"}}");
        send(cohort, enrolled(marker, student, cohort, UUID.randomUUID().toString()));
        waitUntil(() -> processed(marker));

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, ignored));
    }

    @Test
    @DisplayName("Una matricula sin studentId termina en courses.events.DLT")
    void invalidEnrollmentEndsInDeadLetterTopic() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();

        send(cohort, enrolled(eventId, UUID.randomUUID().toString(), cohort, UUID.randomUUID().toString())
                .replaceFirst("\"student_id\":\"[^\"]+\",", ""));

        assertNotNull(consumeFor(TOPIC + ".DLT", eventId), "un alta mal armada va al DLT en vez de perderse");
    }

    @Test
    @DisplayName("Sin puertos de holds, una baja no se pierde: va al DLT y la cuenta sigue activa")
    void unenrollmentWithoutPortsEndsInDeadLetterTopic() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        String enrollment = UUID.randomUUID().toString();
        String unenrollEventId = UUID.randomUUID().toString();
        send(cohort, enrolled(UUID.randomUUID().toString(), student, cohort, enrollment));
        waitUntil(() -> accounts(student, cohort) == 1);

        send(cohort, unenrolled(unenrollEventId, student, cohort, enrollment));

        assertNotNull(consumeFor(TOPIC + ".DLT", unenrollEventId), "la baja queda guardada en el DLT");
        assertEquals(1, activeAccounts(student, cohort), "la baja no se aplica a medias");
        assertEquals(false, processed(unenrollEventId), "el rollback deshace tambien el claim de la baja");
    }

    @Test
    @DisplayName("Un archivado se guarda como pendiente sin tocar cuentas, y el guard frena altas nuevas en esa cohorte")
    void archiveIsKeptPendingAndBlocksEnrollments() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        send(cohort, enrolled(UUID.randomUUID().toString(), student, cohort, UUID.randomUUID().toString()));
        waitUntil(() -> accounts(student, cohort) == 1);

        send(cohort, archived(UUID.randomUUID().toString(), cohort));
        waitUntil(() -> "PENDING".equals(archiveStatus(cohort)));
        assertEquals(1, activeAccounts(student, cohort), "sin puertos, ninguna cuenta se archiva a medias");

        String lateEnrollment = UUID.randomUUID().toString();
        send(cohort, enrolled(lateEnrollment, UUID.randomUUID().toString(), cohort, UUID.randomUUID().toString()));
        assertNotNull(consumeFor(TOPIC + ".DLT", lateEnrollment), "un alta en una cohorte archivada se rechaza");
    }

    private int activeAccounts(String student, String cohort) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE student_id = ? "
                + "AND course_cohort_id = ? AND is_active = 1", Integer.class, student, cohort);
        return rows == null ? 0 : rows;
    }

    private String archiveStatus(String cohort) {
        List<String> status = jdbc.queryForList("SELECT status FROM cohort_archive_jobs WHERE course_cohort_id = ?",
                String.class, cohort);
        return status.isEmpty() ? null : status.get(0);
    }

    private static String unenrolled(String eventId, String student, String cohort, String enrollment) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"STUDENT_UNENROLLED\",\"event_version\":1,"
                + "\"producer\":\"tema-02-cursos-matricula\",\"payload\":{\"enrollment_id\":\"" + enrollment + "\","
                + "\"course_cohort_id\":\"" + cohort + "\",\"student_id\":\"" + student + "\","
                + "\"reason\":\"Baja solicitada por el alumno\",\"performed_by_user_id\":\"" + student + "\","
                + "\"unenrolled_at\":\"2026-09-13T23:40:00Z\"}}";
    }

    private static String archived(String eventId, String cohort) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"COURSE_COHORT_ARCHIVED\",\"event_version\":1,"
                + "\"producer\":\"tema-02-cursos-matricula\",\"payload\":{\"course_cohort_id\":\"" + cohort + "\","
                + "\"course_base_id\":\"" + UUID.randomUUID() + "\",\"archived_at\":\"2026-12-20T20:00:00Z\"}}";
    }

    private int accounts(String student, String cohort) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM student_accounts WHERE student_id = ? "
                + "AND course_cohort_id = ?", Integer.class, student, cohort);
        return rows == null ? 0 : rows;
    }

    private int initialCredits(String accountId, int quantity) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM lives_ledgers WHERE account_id = ? "
                + "AND movement_type = 'INITIAL_CREDIT' AND quantity = ? AND lives_after = ?",
                Integer.class, accountId, quantity, quantity);
        return rows == null ? 0 : rows;
    }

    private boolean processed(String eventId) {
        Integer rows = jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?",
                Integer.class, eventId);
        return rows != null && rows > 0;
    }

    private static String enrolled(String eventId, String student, String cohort, String enrollment) {
        return "{\"event_id\":\"" + eventId + "\",\"event_type\":\"STUDENT_ENROLLED\",\"event_version\":1,"
                + "\"timestamp\":\"2026-09-13T23:35:00Z\",\"producer\":\"tema-02-cursos-matricula\","
                + "\"payload\":{\"enrollment_id\":\"" + enrollment + "\",\"course_cohort_id\":\"" + cohort + "\","
                + "\"student_id\":\"" + student + "\",\"validation_type\":\"ROSTER_MATCH\","
                + "\"enrolled_at\":\"2026-09-13T23:35:00Z\"}}";
    }

    /** Publishes like Courses: raw JSON with a String serializer, all keys on the cohort. */
    private static void send(String key, String json) throws Exception {
        Map<String, Object> config = Map.of(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers());
        try (KafkaProducer<String, String> producer =
                     new KafkaProducer<>(config, new StringSerializer(), new StringSerializer())) {
            producer.send(TestOrganizations.kafkaRecord(TOPIC, key, json)).get(30, TimeUnit.SECONDS);
        }
    }

    private static void waitUntil(BooleanSupplier condition) throws InterruptedException {
        long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(200);
        }
        throw new AssertionError("condition not met within " + TIMEOUT_MILLIS + " ms");
    }

    private static ConsumerRecord<String, String> consumeFor(String topic, String marker) {
        Map<String, Object> config = Map.of(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers(),
                ConsumerConfig.GROUP_ID_CONFIG, "test-" + UUID.randomUUID(),
                ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "earliest");
        try (KafkaConsumer<String, String> consumer =
                     new KafkaConsumer<>(config, new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of(topic));
            long deadline = System.currentTimeMillis() + TIMEOUT_MILLIS;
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
}
