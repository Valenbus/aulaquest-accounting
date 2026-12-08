package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxCleanupJob;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.TimeZone;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Outbox timestamps are instants, whatever the zone of the JVM (issue #298).
 *
 * <p>The base keeps them in UTC: MysqlConnectionConfig forces the session to UTC. The bug was on
 * the Java side. Mapped as LocalDateTime, a DATETIME came back through a Timestamp rendered in the
 * JVM default zone, so on a machine at -03 the envelope timestamp was three hours early; and a
 * {@code LocalDateTime.now(UTC)} written back was read as JVM local time, so published_at landed
 * three hours late in the base. Mapped as Instant there is no wall clock to misread.</p>
 *
 * <p>The platform never showed it: the containers run in UTC, where both readings coincide. That
 * is why every test here runs under a non-UTC default zone; under UTC they would pass either way.
 * Surefire runs the classes one at a time, and each test restores the zone it found.</p>
 */
class OutboxTimestampTimeZoneMySqlIntegrationTest extends AbstractMessagingIntegrationTest {

    /** A zone three hours behind UTC, like the team's machines. */
    private static final TimeZone ARGENTINA = TimeZone.getTimeZone("America/Argentina/Buenos_Aires");

    @Autowired
    private JpaOutboxEventRepository outbox;

    @Autowired
    private OutboxPublicationRecorder recorder;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private OutboxCleanupJob cleanupJob;

    @Autowired
    private EventPublisher publisher;

    @TestConfiguration
    static class FakeTransport {
        /** Primary because the real KafkaEventPublisher exists too. */
        @Bean
        @Primary
        EventPublisher recordingEventPublisher() {
            return new RecordingEventPublisher();
        }
    }

    @BeforeEach
    void emptyOutbox() {
        // The relay publishes every pending row: the envelope test must only see its own.
        jdbc.update("DELETE FROM outbox_events");
        ((RecordingEventPublisher) publisher).clear();
    }

    @Test
    @DisplayName("el timestamp del sobre publicado es el instante real aunque la JVM no este en UTC")
    void theEnvelopeTimestampIsTheRealInstantOutsideUtc() {
        // The symptom of #298 end to end: the relay reads the row and builds the envelope.
        long id = insertRow();
        inZone(ARGENTINA, relay::publishPending);

        RecordingEventPublisher.Sent sent = ((RecordingEventPublisher) publisher).getSent().get(0);
        assertThat(sent.envelope().getTimestamp().toInstant())
                .as("con LocalDateTime el sobre salia 3 h antes en una JVM a -03")
                .isEqualTo(columnAsUtcInstant("created_datetime", id));
    }

    @Test
    @DisplayName("created_datetime se lee como el instante real aunque la JVM no este en UTC")
    void theCreationInstantIsReadCorrectlyOutsideUtc() {
        long id = insertRow();
        Instant read = inZone(ARGENTINA,
                () -> transactions.execute(status -> outbox.findById(id).orElseThrow().getCreatedDatetime()));

        // The column read as text is the reference: no driver conversion and no JVM zone can touch
        // it. Do not build it with Timestamp.toLocalDateTime(): that is the very bug, and it would
        // shift the reference instead of the value under test.
        assertThat(read)
                .as("con LocalDateTime este desvio era de 10800 s exactos en una JVM a -03")
                .isEqualTo(columnAsUtcInstant("created_datetime", id));
    }

    @Test
    @DisplayName("published_at se guarda en UTC aunque la JVM no este en UTC")
    void thePublicationInstantIsStoredInUtcOutsideUtc() {
        Instant published = Instant.parse("2026-10-18T15:00:00Z");

        String stored = inZone(ARGENTINA, () -> {
            long id = insertRow();
            recorder.markPublished(List.of(id), published);
            // Read as text so no driver conversion can hide what is really in the column.
            return jdbc.queryForObject(
                    "SELECT DATE_FORMAT(published_at, '%Y-%m-%d %H:%i:%s') FROM outbox_events WHERE id = ?",
                    String.class, id);
        });

        assertThat(stored)
                .as("con LocalDateTime.now(UTC) la columna quedaba 3 h adelantada en una JVM a -03")
                .isEqualTo("2026-10-18 15:00:00");
    }

    @Test
    @DisplayName("la limpieza y la publicacion miden con la misma vara aunque la JVM no este en UTC")
    void cleanupAndPublicationAgreeOutsideUtc() {
        // Before the fix both were three hours off in the same direction and cancelled out: fixing
        // only one of them would have shifted the cleanup. This pins them to each other, through
        // the job itself so its own threshold (seven days by default) is the one under test.
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);

        long[] ids = inZone(ARGENTINA, () -> {
            long old = insertRow();
            long recent = insertRow();
            recorder.markPublished(List.of(old), now.minus(Duration.ofDays(10)));
            recorder.markPublished(List.of(recent), now.minus(Duration.ofHours(1)));
            cleanupJob.deleteOldPublishedEvents();
            return new long[] {old, recent};
        });

        assertThat(rowExists(ids[0])).as("publicada hace 10 dias: se borra").isFalse();
        assertThat(rowExists(ids[1])).as("publicada hace una hora: queda").isTrue();
    }

    private long insertRow() {
        String eventId = UUID.randomUUID().toString();
        jdbc.update("INSERT INTO outbox_events (event_id, organization_id, aggregate_type, aggregate_id, partition_key, "
                        + "event_type, payload, created_user, last_updated_user) "
                        + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', 'COIN_HOLD', ?, 'key', 'HOLD_CREATED', '{}', ?, ?)",
                eventId, UUID.randomUUID().toString(), SYSTEM, SYSTEM);
        return jdbc.queryForObject("SELECT id FROM outbox_events WHERE event_id = ?", Long.class, eventId);
    }

    private Instant columnAsUtcInstant(String column, long id) {
        String text = jdbc.queryForObject("SELECT DATE_FORMAT(" + column + ", '%Y-%m-%dT%H:%i:%s.%fZ') "
                + "FROM outbox_events WHERE id = ?", String.class, id);
        return Instant.parse(text);
    }

    private boolean rowExists(long id) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE id = ?", Integer.class, id) == 1;
    }

    private static <T> T inZone(TimeZone zone, Supplier<T> action) {
        TimeZone previous = TimeZone.getDefault();
        TimeZone.setDefault(zone);
        try {
            return action.get();
        } finally {
            TimeZone.setDefault(previous);
        }
    }

    /** Fixed actor of the rows this test writes. */
    private static final String SYSTEM = "00000000-0000-0000-0000-000000000000";
}
