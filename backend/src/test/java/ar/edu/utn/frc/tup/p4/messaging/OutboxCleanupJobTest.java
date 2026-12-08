package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxCleanupJob;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.sql.Statement;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Escenarios D del plan: la limpieza del outbox, verificada contra MySQL real.
 */
class OutboxCleanupJobTest extends AbstractMessagingIntegrationTest {

    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    @Autowired
    private OutboxCleanupJob cleanupJob;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private OutboxPublicationRecorder recorder;

    @Autowired
    private MessagingProperties properties;

    @BeforeEach
    void limpiarTablas() {
        jdbcTemplate.update("DELETE FROM outbox_events");
        jdbcTemplate.update("DELETE FROM processed_events");
    }

    /**
     * Inserta una fila publicada en ese instante, o pendiente con null. Un Instant, no una hora
     * de pared: la sesion va forzada a UTC, asi que la fila no depende de la zona de la JVM.
     */
    private String insertRow(Instant publishedAt) {
        String eventId = UUID.randomUUID().toString();
        jdbcTemplate.update(
                "INSERT INTO outbox_events (event_id, organization_id, aggregate_type, aggregate_id, partition_key, "
                        + "event_type, payload, published_at, created_user, last_updated_user, is_active) "
                        + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', 'COIN_HOLD', 'acc-1', 'stu:crs', 'HOLD_CREATED', '{}', ?, ?, ?, TRUE)",
                eventId, publishedAt == null ? null : Timestamp.from(publishedAt), SYSTEM_USER, SYSTEM_USER);
        return eventId;
    }

    private int countOutbox(String eventId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ?", Integer.class, eventId);
        return count == null ? 0 : count;
    }

    @Test
    @DisplayName("D.21 - borra solo las filas publicadas mas viejas que el umbral")
    void deletesOnlyOldPublishedRows() {
        String vieja = insertRow(Instant.now().minus(Duration.ofDays(30)));
        String reciente = insertRow(Instant.now().minus(Duration.ofHours(2)));

        int borradas = cleanupJob.deleteOldPublishedEvents();

        assertEquals(1, borradas);
        assertEquals(0, countOutbox(vieja), "la publicada hace 30 dias se borra");
        assertEquals(1, countOutbox(reciente), "la publicada hace dos horas se conserva");
    }

    @Test
    @DisplayName("D.22 - no borra filas pendientes, sin importar su antiguedad")
    void neverDeletesPendingRows() {
        String pendienteVieja = insertRow(null);

        int borradas = cleanupJob.deleteOldPublishedEvents();

        assertEquals(0, borradas);
        assertEquals(1, countOutbox(pendienteVieja),
                "una fila sin publicar es un evento que todavia nadie vio: borrarla seria perderlo");
    }

    @Test
    @DisplayName("D.23 - processed_events no se toca: es la memoria de que mensajes se vieron")
    void processedEventsIsLeftAlone() {
        jdbcTemplate.update(
                "INSERT INTO processed_events (organization_id, event_id, event_type, source_service, processed_at, "
                        + "created_user, last_updated_user, is_active) "
                        + "VALUES ('" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, 'HOLD_CREATE_REQUESTED', 'tema-09-mercado', NOW(6), ?, ?, TRUE)",
                UUID.randomUUID().toString(), SYSTEM_USER, SYSTEM_USER);
        insertRow(Instant.now().minus(Duration.ofDays(30)));

        cleanupJob.deleteOldPublishedEvents();

        Integer restantes = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM processed_events", Integer.class);
        assertEquals(1, restantes,
                "el outbox es transitorio, processed_events no: sin el, Accounting olvida que mensajes proceso");
    }

    @Test
    @DisplayName("D.25 - borra todo en varias tandas, sin tocar las pendientes ni las recientes")
    void deletesEverythingInSeveralBatches() {
        for (int i = 0; i < 5; i++) {
            insertRow(Instant.now().minus(Duration.ofDays(30)));
        }
        String pendiente = insertRow(null);
        String reciente = insertRow(Instant.now().minus(Duration.ofHours(2)));
        int batchSize = properties.getCleanupBatchSize();
        properties.setCleanupBatchSize(2);
        try (LogCapture log = LogCapture.start(OutboxCleanupJob.class, Level.INFO)) {
            assertEquals(5, cleanupJob.deleteOldPublishedEvents());

            assertTrue(log.messages().stream().anyMatch(message -> message.endsWith("borradas en 3 tandas")),
                    "5 filas en tandas de 2: dos llenas y una de 1 " + log.messages());
        } finally {
            properties.setCleanupBatchSize(batchSize);
        }
        assertEquals(1, countOutbox(pendiente));
        assertEquals(1, countOutbox(reciente));
        Integer viejas = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE published_at < NOW(6) - INTERVAL 7 DAY", Integer.class);
        assertEquals(0, viejas);
    }

    // B19. Un trigger de prueba hace dormir al DELETE sobre la ultima fila vieja, con los
    // locks de lo ya recorrido tomados: el job real queda abierto el tiempo suficiente para
    // escribir en el outbox desde otro hilo. En REPEATABLE READ el borrado deja bloqueadas
    // tambien las filas que no borra (las pendientes): el relay no puede marcarlas
    // publicadas hasta que la limpieza termina. Ademas, terminado el DELETE y hasta el
    // commit, el hueco del final de la tabla queda bloqueado para los inserts nuevos.
    @Test
    @DisplayName("D.24 - mientras corre la limpieza, el relay marca y los inserts entran sin esperar")
    void theOutboxStaysWritableDuringTheCleanup() throws Exception {
        for (int i = 0; i < 3; i++) {
            insertRow(Instant.now().minus(Duration.ofDays(30)));
        }
        for (int i = 0; i < 200; i++) {
            insertRow(Instant.now().minus(Duration.ofHours(1)));
        }
        String pending = insertRow(null);
        String sentinel = insertRow(Instant.now().minus(Duration.ofDays(20)));
        jdbcTemplate.execute("CREATE TRIGGER trg_test_outbox_slow_delete BEFORE DELETE ON outbox_events "
                + "FOR EACH ROW BEGIN IF OLD.event_id = '" + sentinel + "' THEN DO SLEEP(4); END IF; END");
        try {
            CompletableFuture<Integer> cleanup = CompletableFuture.supplyAsync(cleanupJob::deleteOldPublishedEvents);
            awaitTheCleanupAsleep();

            long started = System.nanoTime();
            recorder.markPublished(List.of(idOf(pending)), Instant.now());
            long markMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
            started = System.nanoTime();
            String inserted = insertPendingWithShortLockWait();
            long insertMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);

            assertTrue(markMillis < 1_500, "el relay espero " + markMillis + " ms para marcar una fila pendiente");
            assertTrue(insertMillis < 1_500, "el insert espero " + insertMillis + " ms al borrado");
            assertEquals(4, cleanup.get(30, TimeUnit.SECONDS), "la limpieza borra las cuatro filas viejas");
            assertEquals(1, countOutbox(inserted), "la fila nueva queda pendiente");
            assertEquals(1, countOutbox(pending), "la recien publicada no entra en el umbral");
        } finally {
            jdbcTemplate.execute("DROP TRIGGER IF EXISTS trg_test_outbox_slow_delete");
        }
    }

    private long idOf(String eventId) {
        Long id = jdbcTemplate.queryForObject("SELECT id FROM outbox_events WHERE event_id = ?", Long.class, eventId);
        return id == null ? -1 : id;
    }

    private void awaitTheCleanupAsleep() throws InterruptedException {
        long deadline = System.currentTimeMillis() + 10_000;
        while (System.currentTimeMillis() < deadline) {
            Integer sleeping = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM information_schema.PROCESSLIST WHERE STATE = 'User sleep'", Integer.class);
            if (sleeping != null && sleeping > 0) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(50);
        }
        throw new AssertionError("la limpieza no llego a la fila centinela");
    }

    // Con 3 s de espera de lock: si el insert queda bloqueado, falla en vez de esperar 50 s.
    private String insertPendingWithShortLockWait() {
        String eventId = UUID.randomUUID().toString();
        return jdbcTemplate.execute((ConnectionCallback<String>) connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET SESSION innodb_lock_wait_timeout = 3");
                statement.executeUpdate("INSERT INTO outbox_events (event_id, organization_id, aggregate_type, "
                        + "aggregate_id, partition_key, event_type, payload, published_at, created_user, "
                        + "last_updated_user, is_active) VALUES ('" + eventId + "', '"
                        + TestOrganizations.TEST_ORGANIZATION_ID + "', 'COIN_HOLD', 'acc-2', 'stu:crs', "
                        + "'HOLD_CREATED', '{}', NULL, '" + SYSTEM_USER + "', '" + SYSTEM_USER + "', TRUE)");
            } finally {
                try (Statement reset = connection.createStatement()) {
                    reset.execute("SET SESSION innodb_lock_wait_timeout = DEFAULT");
                }
            }
            return eventId;
        });
    }
}
