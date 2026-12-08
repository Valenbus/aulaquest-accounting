package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.UnroutableEventException;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventWriter;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Escenarios B del plan: el puerto de outbox, verificado contra MySQL real.
 */
class OutboxEventWriterTest extends AbstractMessagingIntegrationTest {

    private static final String AGGREGATE_ID = "acc-1";
    private static final String PARTITION_KEY = "stu-8821:crs-14";
    private static final String EVENT_TYPE = "HOLD_CREATED";
    private static final String PAYLOAD = "{\"hold_id\": \"h-9f21\", \"amount\": 1500.00}";
    private static final String FIRST_TRACE = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";
    private static final String RETRY_TRACE = "00-0af7651916cd43dd8448eb211c80319c-b7ad6b7169203331-01";

    @Autowired
    private OutboxEventPort outboxEventPort;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static String newEventId() {
        return UUID.randomUUID().toString();
    }

    private static OutboxMessage message(String eventId) {
        return new OutboxMessage(eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD,
                AGGREGATE_ID, PARTITION_KEY, EVENT_TYPE, PAYLOAD);
    }

    private static OutboxMessage globalCatalogMessage(String eventId) {
        return new OutboxMessage(eventId, AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG,
                "T08_ACCOUNTING", "T08_ACCOUNTING", OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE, PAYLOAD);
    }

    private void append(String eventId) {
        outboxEventPort.append(message(eventId));
    }

    private void resendInTransaction(String eventId) {
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.resend(message(eventId)));
    }

    private void appendTraced(String eventId, String traceparent) {
        TraceContext.Scope trace = TraceContext.open(traceparent);
        try (trace) {
            transactionTemplate.executeWithoutResult(status -> append(eventId));
        }
    }

    private void resendTraced(String eventId, String traceparent) {
        TraceContext.Scope trace = TraceContext.open(traceparent);
        try (trace) {
            resendInTransaction(eventId);
        }
    }

    private String traceOf(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT traceparent FROM outbox_events WHERE event_id = ?", String.class, eventId);
    }

    @AfterEach
    void clearTrace() {
        MDC.clear();
    }

    private void markPublished(String eventId) {
        jdbcTemplate.update("UPDATE outbox_events SET published_at = NOW(6) WHERE event_id = ?", eventId);
    }

    private long idOf(String eventId) {
        Long id = jdbcTemplate.queryForObject(
                "SELECT id FROM outbox_events WHERE event_id = ?", Long.class, eventId);
        return id == null ? -1 : id;
    }

    @Test
    @DisplayName("B.10 - append inserta la fila con published_at = NULL dentro de la transaccion del llamador")
    void appendsPendingRowInsideTheCallerTransaction() {
        String eventId = newEventId();

        transactionTemplate.executeWithoutResult(status -> append(eventId));

        Map<String, Object> row = readRow(eventId);
        assertNull(row.get("published_at"), "la fila nace pendiente: publicarla es tarea exclusiva del relay");
        assertEquals(AggregateTopicResolver.AGGREGATE_COIN_HOLD, row.get("aggregate_type"));
        assertEquals(PARTITION_KEY, row.get("partition_key"));
        assertEquals(EVENT_TYPE, row.get("event_type"));
    }

    // #590: the organization of the row (and so of its header and envelope,
    // which the relay reads from the row) is lower case, whatever case it came in.
    @Test
    @DisplayName("An organization that arrives in upper case is stored in lower case")
    void anOrganizationThatArrivesInUpperCaseIsStoredInLowerCase() {
        String eventId = newEventId();
        String upperCase = "7B1F9A2C-3D4E-4F50-8A6B-9C0D1E2F3A4B";

        try (OrganizationContext.Scope ignored = OrganizationContext.open(upperCase)) {
            transactionTemplate.executeWithoutResult(status -> append(eventId));
        }

        assertEquals(upperCase.toLowerCase(Locale.ROOT), readRow(eventId).get("organization_id"));
    }

    @Test
    @DisplayName("Global catalog publication is stored without an organization")
    void appendsGlobalCatalogWithoutAnOrganization() {
        String eventId = newEventId();

        transactionTemplate.executeWithoutResult(status -> outboxEventPort.appendGlobal(globalCatalogMessage(eventId)));

        Map<String, Object> row = readRow(eventId);
        assertNull(row.get("organization_id"));
        assertEquals(AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG, row.get("aggregate_type"));
        assertEquals(OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE, row.get("event_type"));
    }

    @Test
    @DisplayName("Only the parameter catalog can use the global outbox path")
    void globalOutboxPathRejectsTenantEvents() {
        String eventId = newEventId();
        OutboxMessage tenantEvent = message(eventId);

        assertThrows(IllegalArgumentException.class,
                () -> transactionTemplate.executeWithoutResult(status -> outboxEventPort.appendGlobal(tenantEvent)));
        assertEquals(0, countRows(eventId));
    }

    @Test
    @DisplayName("The tenant outbox path rejects the global parameter catalog")
    void tenantOutboxPathRejectsGlobalCatalog() {
        String eventId = newEventId();

        assertThrows(IllegalArgumentException.class, () -> transactionTemplate.executeWithoutResult(status ->
                outboxEventPort.append(globalCatalogMessage(eventId))));
        assertEquals(0, countRows(eventId));
    }

    @Test
    @DisplayName("B.11 - si la transaccion del llamador hace rollback, la fila de outbox no queda persistida")
    void rollbackDiscardsTheEvent() {
        String eventId = newEventId();

        transactionTemplate.executeWithoutResult(status -> {
            append(eventId);
            status.setRollbackOnly();
        });

        assertEquals(0, countRows(eventId), "sin cambio de negocio no puede quedar el evento que lo anunciaba");
    }

    @Test
    @DisplayName("B.12 - append fuera de un contexto transaccional falla explicitamente")
    void refusesToAppendOutsideATransaction() {
        assertThrows(IllegalTransactionStateException.class, () -> append(newEventId()),
                "el puerto se une a la transaccion del llamador, nunca abre una propia");
    }

    @Test
    @DisplayName("Organizacion - sin un alcance abierto, append y resend fallan antes de escribir la fila")
    void refusesToWriteWithoutAnOrganization() throws Exception {
        // The test organization scope belongs to the test thread; another thread must open its own.
        String appended = newEventId();
        String resent = newEventId();
        ExecutorService noOrganization = Executors.newSingleThreadExecutor();
        try {
            assertRefused(noOrganization, () -> transactionTemplate.executeWithoutResult(status -> append(appended)));
            assertRefused(noOrganization, () -> resendInTransaction(resent));
            assertEquals(0, countRows(appended));
            assertEquals(0, countRows(resent));
        } finally {
            noOrganization.shutdownNow();
        }
    }

    private static void assertRefused(ExecutorService outsideAnyOrganization, Runnable write) throws Exception {
        ExecutionException failure = assertThrows(ExecutionException.class,
                () -> outsideAnyOrganization.submit(write).get());
        assertInstanceOf(IllegalStateException.class, failure.getCause());
    }

    @Test
    @DisplayName("B.13 - dos eventos con el mismo event_id violan la unicidad, nunca duplican la fila")
    void eventIdIsUnique() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));

        assertThrows(DataIntegrityViolationException.class,
                () -> transactionTemplate.executeWithoutResult(status -> append(eventId)));
        assertEquals(1, countRows(eventId));
    }

    @Test
    @DisplayName("Ruteo - un aggregateType sin topico registrado falla al escribir y no deja fila pendiente")
    void unroutableEventsAreRejectedBeforeBeingStored() {
        String eventId = newEventId();

        assertThrows(UnroutableEventException.class,
                () -> transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(
                        new OutboxMessage(eventId, "DOMINIO_INEXISTENTE", AGGREGATE_ID,
                                PARTITION_KEY, EVENT_TYPE, PAYLOAD))),
                "el dueno del dominio se entera en su propia transaccion, no cuando el relay ya no puede publicar");
        assertEquals(0, countRows(eventId));
    }

    @Test
    @DisplayName("Sobre - el payload viaja tal cual lo escribio el dominio, sin reinterpretarlo")
    void payloadIsStoredVerbatim() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));

        String stored = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_events WHERE event_id = ?", String.class, eventId);

        assertTrue(stored != null && stored.contains("h-9f21"),
                "el contenido del payload es responsabilidad del dominio que lo construye");
    }

    @Test
    @DisplayName("Reenvio - una respuesta ya publicada vuelve a quedar pendiente, en la misma fila y con el mismo eventId")
    void resendRearmsAPublishedReply() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));
        markPublished(eventId);
        long originalId = idOf(eventId);

        resendInTransaction(eventId);

        Map<String, Object> row = readRow(eventId);
        assertNull(row.get("published_at"), "el relay tiene que volver a mandarla");
        assertEquals(originalId, idOf(eventId), "se rearma la fila existente, no se crea otra");
        assertEquals(1, countRows(eventId));
        assertEquals(EVENT_TYPE, row.get("event_type"));
    }

    @Test
    @DisplayName("Reenvio - si la limpieza ya borro la respuesta, se reinserta con el mismo eventId y el mismo payload")
    void resendReinsertsAPurgedReply() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));
        markPublished(eventId);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE event_id = ?", eventId);

        resendInTransaction(eventId);

        Map<String, Object> row = readRow(eventId);
        assertNull(row.get("published_at"));
        assertEquals(AggregateTopicResolver.AGGREGATE_COIN_HOLD, row.get("aggregate_type"));
        assertEquals(PARTITION_KEY, row.get("partition_key"));
        String stored = jdbcTemplate.queryForObject(
                "SELECT payload FROM outbox_events WHERE event_id = ?", String.class, eventId);
        assertTrue(stored != null && stored.contains("h-9f21"), "es la misma respuesta, no una nueva");
    }

    @Test
    @DisplayName("Reenvio - una respuesta que el relay todavia no publico queda como estaba, sin duplicarse")
    void resendLeavesAPendingReplyUntouched() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));
        long originalId = idOf(eventId);

        resendInTransaction(eventId);
        resendInTransaction(eventId);

        assertEquals(1, countRows(eventId), "reenviar dos veces nunca deja dos filas");
        assertEquals(originalId, idOf(eventId));
        assertNull(readRow(eventId).get("published_at"));
    }

    @Test
    @DisplayName("Reenvio - fuera de un contexto transaccional falla explicitamente")
    void refusesToResendOutsideATransaction() {
        String eventId = newEventId();

        assertThrows(IllegalTransactionStateException.class, () -> outboxEventPort.resend(message(eventId)),
                "el reenvio se une a la transaccion del llamador, que registra el comando repetido");
        assertEquals(0, countRows(eventId));
    }

    @Test
    @DisplayName("Reenvio - si la transaccion del llamador hace rollback, la respuesta sigue marcada como publicada")
    void rollbackDiscardsTheResend() {
        String eventId = newEventId();
        transactionTemplate.executeWithoutResult(status -> append(eventId));
        markPublished(eventId);

        transactionTemplate.executeWithoutResult(status -> {
            outboxEventPort.resend(message(eventId));
            status.setRollbackOnly();
        });

        assertNotNull(readRow(eventId).get("published_at"), "sin commit no hay reenvio");
    }

    @Test
    @DisplayName("Reenvio - un aggregateType sin topico falla en la transaccion del llamador y no deja fila")
    void unroutableResendIsRejected() {
        String eventId = newEventId();

        assertThrows(UnroutableEventException.class,
                () -> transactionTemplate.executeWithoutResult(status -> outboxEventPort.resend(
                        new OutboxMessage(eventId, "DOMINIO_INEXISTENTE", AGGREGATE_ID,
                                PARTITION_KEY, EVENT_TYPE, PAYLOAD))));
        assertEquals(0, countRows(eventId));
    }

    @Test
    @DisplayName("Traza - append guarda la traza vigente, y la auditoria tambien")
    void appendStoresTheCurrentTrace() {
        String eventId = newEventId();

        appendTraced(eventId, FIRST_TRACE);

        assertEquals(FIRST_TRACE, traceOf(eventId), "el relay la va a mandar como header traceparent");
        assertEquals(FIRST_TRACE, jdbcTemplate.queryForObject(
                "SELECT traceparent FROM outbox_events_audit WHERE event_id = ?", String.class, eventId),
                "el trigger de INSERT copia la columna nueva");
    }

    @Test
    @DisplayName("Traza - sin traza, o con una que no es W3C, la fila queda sin traza y la transaccion sigue")
    void appendNeverStoresAnInvalidTrace() {
        String withoutTrace = newEventId();
        String withGarbage = newEventId();

        transactionTemplate.executeWithoutResult(status -> append(withoutTrace));
        MDC.put("traceparent", "basura que no entra en la columna y no es una traza W3C");
        transactionTemplate.executeWithoutResult(status -> append(withGarbage));

        assertNull(traceOf(withoutTrace));
        assertNull(traceOf(withGarbage), "un header basura no puede romper la transaccion de negocio");
    }

    @Test
    @DisplayName("Traza - reenviar una respuesta ya publicada la manda con la traza de la entrega repetida")
    void resendOfAPublishedReplyTakesTheRetryTrace() {
        String eventId = newEventId();
        appendTraced(eventId, FIRST_TRACE);
        markPublished(eventId);

        resendTraced(eventId, RETRY_TRACE);

        assertEquals(RETRY_TRACE, traceOf(eventId), "el reenvio lo causa la entrega repetida");
        assertEquals(FIRST_TRACE, jdbcTemplate.queryForObject(
                "SELECT traceparent FROM outbox_events_audit WHERE event_id = ?", String.class, eventId),
                "la traza original queda en la auditoria");
    }

    @Test
    @DisplayName("Traza - si la entrega repetida no trae traza, la respuesta conserva la original")
    void resendWithoutTraceKeepsTheOriginal() {
        String eventId = newEventId();
        appendTraced(eventId, FIRST_TRACE);
        markPublished(eventId);

        resendInTransaction(eventId);

        assertEquals(FIRST_TRACE, traceOf(eventId));
        assertNull(readRow(eventId).get("published_at"), "igual se rearma");
    }

    @Test
    @DisplayName("Traza - una respuesta que todavia no salio conserva la traza del pedido original")
    void resendOfAPendingReplyKeepsItsTrace() {
        String eventId = newEventId();
        appendTraced(eventId, FIRST_TRACE);

        try (LogCapture captured = LogCapture.start(OutboxEventWriter.class, Level.INFO)) {
            resendTraced(eventId, RETRY_TRACE);

            // La linea "sigue pendiente" sale solo cuando rearmOrReinsert devuelve 0: la fila no cambio.
            assertTrue(captured.messages().stream().anyMatch(message -> message.contains(eventId)
                    && message.contains("la fila sigue pendiente")), captured.messages().toString());
        }
        assertEquals(FIRST_TRACE, traceOf(eventId), "la publicacion pendiente la sigue causando el pedido original");
    }

    @Test
    @DisplayName("Traza - una respuesta purgada se reinserta con la traza de la entrega repetida")
    void resendOfAPurgedReplyTakesTheRetryTrace() {
        String eventId = newEventId();
        appendTraced(eventId, FIRST_TRACE);
        markPublished(eventId);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE event_id = ?", eventId);

        resendTraced(eventId, RETRY_TRACE);

        assertEquals(RETRY_TRACE, traceOf(eventId));
    }

    private Map<String, Object> readRow(String eventId) {
        return jdbcTemplate.queryForMap("SELECT * FROM outbox_events WHERE event_id = ?", eventId);
    }

    private int countRows(String eventId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM outbox_events WHERE event_id = ?", Integer.class, eventId);
        return count == null ? 0 : count;
    }
}
