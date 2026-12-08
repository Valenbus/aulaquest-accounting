package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.lang.reflect.Method;
import java.util.Arrays;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Escenarios A del plan: la garantia de idempotencia, verificada contra MySQL real.
 */
class ProcessedEventRepositoryTest extends AbstractMessagingIntegrationTest {

    private static final String EVENT_TYPE = "HOLD_CREATE_REQUESTED";
    private static final String SOURCE = "tema-09-mercado";
    private static final String PAYLOAD = "{\"status\": \"PENDING\", \"hold_id\": \"h-9f21\"}";
    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";

    @Autowired
    private ProcessedEventRepository repository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MeterRegistry meterRegistry;

    private double duplicateCount() {
        Counter counter = meterRegistry.find(MessagingMetrics.INBOUND_DUPLICATE).tag("event_type", EVENT_TYPE).counter();
        return counter == null ? 0 : counter.count();
    }

    private static String newEventId() {
        return UUID.randomUUID().toString();
    }

    private <T> T inTransaction(Callable<T> work) {
        return transactionTemplate.execute(status -> {
            try {
                return work.call();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
    }

    @Test
    @DisplayName("A.1/A.2 - registerIfAbsent devuelve 1 la primera vez y 0 la segunda, sin excepcion")
    void registersOnceAndReportsDuplicate() {
        String eventId = newEventId();
        double before = duplicateCount();

        int first = inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));
        assertEquals(before, duplicateCount(), "un mensaje nuevo no es un duplicado");
        int second = inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));

        assertEquals(1, first, "el primer registro tiene que insertar");
        assertEquals(0, second, "el duplicado tiene que devolver 0, no lanzar excepcion");
        assertEquals(before + 1, duplicateCount(), "el duplicado se cuenta con su eventType");
    }

    @Test
    @DisplayName("A.3 - un duplicado no pisa processed_at ni ningun otro campo del registro existente")
    void duplicateDoesNotOverwriteTheExistingRow() {
        String eventId = newEventId();
        inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));
        LocalDateTime processedAtBefore = readProcessedAt(eventId);

        inTransaction(() -> repository.registerIfAbsent(eventId, "OTRO_TIPO", "otro-servicio"));

        assertNotNull(processedAtBefore);
        assertEquals(processedAtBefore, readProcessedAt(eventId), "processed_at no se puede reescribir");
        assertEquals(EVENT_TYPE, readColumn(eventId, "event_type"), "event_type no se puede reescribir");
        assertEquals(SOURCE, readColumn(eventId, "source_service"), "source_service no se puede reescribir");
    }

    @Test
    @DisplayName("A.4/A.6 - la respuesta guardada se recupera con findResultPayload")
    void storesAndReadsBackTheResultPayload() {
        String eventId = newEventId();

        int inserted = inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));
        inTransaction(() -> repository.saveResultPayload(eventId, PAYLOAD));
        Optional<String> stored = inTransaction(() -> repository.findResultPayload(eventId));

        assertEquals(1, inserted);
        assertTrue(stored.isPresent(), "la respuesta guardada tiene que poder recuperarse");
        assertEquals(PAYLOAD, stored.get());
    }

    @Test
    @DisplayName("A.5 - findResultPayload devuelve vacio si el mensaje nunca guardo respuesta")
    void returnsEmptyWhenNoResponseWasStored() {
        String eventId = newEventId();
        inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));

        Optional<String> stored = inTransaction(() -> repository.findResultPayload(eventId));

        assertTrue(stored.isEmpty(), "un evento sin respuesta guardada devuelve vacio");
    }

    @Test
    @DisplayName("F.31 - saveResultPayload guarda la respuesta despues de registrar, sin tocar processed_at")
    void savesTheResponseOfAnAlreadyRegisteredCommand() {
        String eventId = newEventId();
        inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));
        LocalDateTime processedAtBefore = readProcessedAt(eventId);

        int updated = inTransaction(() -> repository.saveResultPayload(eventId, PAYLOAD));

        assertEquals(1, updated);
        assertEquals(PAYLOAD, inTransaction(() -> repository.findResultPayload(eventId)).orElseThrow());
        assertEquals(processedAtBefore, readProcessedAt(eventId), "guardar la respuesta no reabre el procesamiento");
    }

    @Test
    @DisplayName("F.33 - saveResultPayload sobre un mensaje nunca registrado no actualiza nada")
    void savingAResponseForAnUnknownMessageUpdatesNothing() {
        int updated = inTransaction(() -> repository.saveResultPayload(newEventId(), PAYLOAD));

        assertEquals(0, updated, "sin registro previo no hay fila que actualizar: es inconsistencia, no un alta");
    }

    @Test
    @DisplayName("A.8 - si la transaccion que registro el 1 hace rollback, no queda ningun fantasma")
    void rollbackLeavesNoRegistration() {
        String eventId = newEventId();

        Integer insideRolledBack = transactionTemplate.execute(status -> {
            int result = repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE);
            status.setRollbackOnly();
            return result;
        });

        assertEquals(1, insideRolledBack);
        assertEquals(1, inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE)),
                "tras el rollback el mensaje sigue sin procesar, asi que vuelve a dar 1");
    }

    @Test
    @DisplayName("Contrato - registrar fuera de una transaccion falla de forma ruidosa")
    void refusesToRegisterOutsideATransaction() {
        assertThrows(IllegalTransactionStateException.class,
                () -> repository.registerIfAbsent(newEventId(), EVENT_TYPE, SOURCE),
                "la idempotencia nunca puede commitear aparte del cambio de negocio que protege");
    }

    @Test
    @DisplayName("Contrato - guardar o leer la respuesta fuera de una transaccion tambien falla")
    void refusesToStoreOrReadTheResponseOutsideATransaction() {
        String eventId = newEventId();
        inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));

        assertThrows(IllegalTransactionStateException.class,
                () -> repository.saveResultPayload(eventId, PAYLOAD),
                "la respuesta se guarda en la misma transaccion que el cambio que la produjo");
        assertThrows(IllegalTransactionStateException.class,
                () -> repository.findResultPayload(eventId),
                "leer la respuesta fuera de una transaccion se tomaria como un mensaje sin respuesta");
        assertTrue(inTransaction(() -> repository.findResultPayload(eventId)).isEmpty(),
                "el intento fallido no dejo ninguna respuesta guardada");
    }

    @Test
    @DisplayName("A.7 - dos hilos con el mismo eventId producen exactamente un 1 y un 0")
    void concurrentConsumersOfTheSameMessageProduceExactlyOneWinner() throws Exception {
        String eventId = newEventId();
        ExecutorService pool = Executors.newFixedThreadPool(2, TestOrganizations.TEST_ORGANIZATION_THREADS);
        try {
            Callable<Integer> attempt = () -> inTransaction(
                    () -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));

            List<Future<Integer>> results = pool.invokeAll(List.of(attempt, attempt));
            int wins = 0;
            int discards = 0;
            for (Future<Integer> result : results) {
                if (result.get() == 1) {
                    wins++;
                } else {
                    discards++;
                }
            }

            assertEquals(1, wins, "exactamente un consumidor puede procesar el mensaje");
            assertEquals(1, discards, "el otro tiene que descartarlo");
        } finally {
            pool.shutdown();
            pool.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    @Test
    @DisplayName("Regresion - sin useAffectedRows un duplicado responderia 1 y la idempotencia quedaria rota")
    void theDriverFlagIsLoadBearing() throws Exception {
        String eventId = newEventId();
        inTransaction(() -> repository.registerIfAbsent(eventId, EVENT_TYPE, SOURCE));

        String urlWithoutFlag = "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getFirstMappedPort()
                + "/" + MYSQL.getDatabaseName();
        try (Connection connection = DriverManager.getConnection(
                urlWithoutFlag, MYSQL.getUsername(), MYSQL.getPassword());
             Statement statement = connection.createStatement()) {

            int reported = statement.executeUpdate(duplicateInsertFor(eventId));

            assertEquals(1, reported,
                    "con useAffectedRows=false el driver informa filas ENCONTRADAS y un duplicado responde 1; "
                            + "por eso MysqlConnectionConfig lo agrega en todos los perfiles");
        }
    }

    @Test
    @DisplayName("El repositorio no expone save(): la unica escritura es la sentencia nativa")
    void repositoryDoesNotExposeSave() {
        boolean exposesSave = Arrays.stream(JpaProcessedEventRepository.class.getMethods())
                .map(Method::getName)
                .anyMatch(name -> "save".equals(name) || name.startsWith("saveAll") || name.startsWith("saveAndFlush"));

        assertFalse(exposesSave, "save() pisa la fila existente sin avisar y rompe la idempotencia");
    }

    private static String duplicateInsertFor(String eventId) {
        return "INSERT INTO processed_events ("
                + "organization_id, event_id, event_type, source_service, processed_at, "
                + "created_user, created_datetime, last_updated_user, last_updated_datetime, is_active) "
                + "VALUES ('" + TestOrganizations.TEST_ORGANIZATION_ID + "', '" + eventId + "', '" + EVENT_TYPE + "', '" + SOURCE + "', NOW(6), "
                + "'" + SYSTEM_USER + "', NOW(6), "
                + "'" + SYSTEM_USER + "', NOW(6), TRUE) "
                + "ON DUPLICATE KEY UPDATE event_id = event_id";
    }

    private LocalDateTime readProcessedAt(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT processed_at FROM processed_events WHERE event_id = ?", LocalDateTime.class, eventId);
    }

    private String readColumn(String eventId, String column) {
        return jdbcTemplate.queryForObject(
                "SELECT " + column + " FROM processed_events WHERE event_id = ?", String.class, eventId);
    }
}
