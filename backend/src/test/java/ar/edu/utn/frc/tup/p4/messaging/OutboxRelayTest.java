package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.PublishResult;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayLock;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

/**
 * Escenarios C del plan: el relay, verificado contra MySQL real.
 */
class OutboxRelayTest extends AbstractMessagingIntegrationTest {

    private static final String PARTITION_KEY = "stu-8821:crs-14";
    private static final String KEY_A = "stu-a:crs-14";
    private static final String KEY_B = "stu-b:crs-14";
    private static final String KEY_C = "stu-c:crs-14";
    private static final String PAYLOAD = "{\"hold_id\": \"h-9f21\"}";
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";
    /** Antiguedad que se le da a las filas en C.14b, medida con el reloj de la JVM. */
    private static final long WAITED_SECONDS = 2;

    @TestConfiguration
    static class FakeTransport {
        /** Primary porque ahora tambien existe el KafkaEventPublisher real. */
        @Bean
        @Primary
        EventPublisher recordingEventPublisher() {
            return new RecordingEventPublisher();
        }
    }

    @Autowired
    private OutboxRelay relay;

    @Autowired
    private OutboxEventPort outboxEventPort;

    @Autowired
    private EventPublisher publisher;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private MessagingProperties messagingProperties;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private MeterRegistry meterRegistry;

    /** Espia sobre el marcado real, para simular que la base falla al marcar. */
    @MockitoSpyBean
    private OutboxPublicationRecorder publicationRecorder;

    private RecordingEventPublisher recorder() {
        return (RecordingEventPublisher) publisher;
    }

    /** Valor acumulado del contador del relay: el contexto es compartido, se comparan diferencias. */
    private double publishCount(PublishResult result) {
        Counter counter = meterRegistry.find(MessagingMetrics.OUTBOX_PUBLISH)
                .tag("result", result.name().toLowerCase(Locale.ROOT)).counter();
        return counter == null ? 0 : counter.count();
    }

    @BeforeEach
    void limpiarOutbox() {
        jdbcTemplate.update("DELETE FROM outbox_events");
        recorder().clear();
        recorder().recover();
        reset(publicationRecorder);
    }

    private String append(String eventType) {
        String eventId = UUID.randomUUID().toString();
        transactionTemplate.executeWithoutResult(status -> outboxEventPort.append(new OutboxMessage(
                eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1",
                PARTITION_KEY, eventType, PAYLOAD)));
        return eventId;
    }

    private Object publishedAtOf(String eventId) {
        return jdbcTemplate.queryForMap(
                "SELECT published_at FROM outbox_events WHERE event_id = ?", eventId).get("published_at");
    }

    @Test
    @DisplayName("C.14 - publica solo las filas pendientes, en orden de id")
    void publishesOnlyPendingRowsInOrder() {
        String first = append("HOLD_CREATED");
        String second = append("HOLD_INCREASED");
        String third = append("HOLD_CONFIRMED");
        double before = publishCount(PublishResult.PUBLISHED);

        int published = relay.publishPending();

        assertEquals(3, published);
        assertEquals(before + 3, publishCount(PublishResult.PUBLISHED), "cada fila publicada se cuenta");
        assertEquals(List.of(first, second, third), recorder().publishedEventIds(),
                "el orden lo da el id autoincremental, no la fecha");

        recorder().clear();
        assertEquals(0, relay.publishPending(), "una segunda corrida no vuelve a publicar lo ya publicado");
        assertTrue(recorder().getSent().isEmpty());
    }

    @Test
    @DisplayName("C.14b - mide el lag solo de las filas que salieron, en segundos reales")
    void recordsThePublishLagOfEachPublishedRow() {
        append("HOLD_CREATED");
        String roto = append("HOLD_INCREASED");
        append("HOLD_CONFIRMED");
        // created_datetime lo pone el reloj de MySQL (DEFAULT CURRENT_TIMESTAMP) y published_at el
        // de la JVM. Si el contenedor va unos ms adelantado, el lag da negativo y el timer lo
        // descarta a proposito (MessagingMetricsTest), asi que la cuenta no sube (#377). Se fija
        // la creacion con el reloj de la JVM para que la espera no dependa de ese desfase.
        // El lag se mide desde pending_since_datetime (MSG-08): se fijan las dos.
        Instant created = Instant.now().minusSeconds(WAITED_SECONDS);
        jdbcTemplate.update("UPDATE outbox_events SET created_datetime = ?, pending_since_datetime = ?",
                created, created);
        recorder().failFor(roto);
        Timer lag = meterRegistry.get(MessagingMetrics.OUTBOX_PUBLISH_LAG).timer();
        long countBefore = lag.count();
        double secondsBefore = lag.totalTime(TimeUnit.SECONDS);

        relay.publishPending();

        assertEquals(countBefore + 1, lag.count(),
                "solo la fila que salio: la que fallo y la posterior siguen pendientes");
        double waited = lag.totalTime(TimeUnit.SECONDS) - secondsBefore;
        // created_datetime es un Instant, asi que la espera no depende de la zona de la JVM:
        // unos segundos de margen alcanzan aunque la maquina este cargada.
        // La guarda de zona es OutboxTimestampTimeZoneMySqlIntegrationTest, que corre a -03.
        assertTrue(waited >= WAITED_SECONDS && waited < WAITED_SECONDS + 10,
                "la fila espero desde su creacion hasta salir en esta corrida: " + waited + " s");
    }

    @Test
    @DisplayName("MSG-08: una fila rearmada por un reenvio mide el lag desde el rearmado, no desde su alta")
    void aRearmedRowMeasuresItsLagFromTheRearm() {
        append("HOLD_CREATED");
        Instant now = Instant.now();
        // Alta hace 3 dias y rearmado de un reenvio (pending_since_datetime) recien.
        jdbcTemplate.update("UPDATE outbox_events SET created_datetime = ?, pending_since_datetime = ?",
                now.minus(java.time.Duration.ofDays(3)), now.minusSeconds(WAITED_SECONDS));
        Timer lag = meterRegistry.get(MessagingMetrics.OUTBOX_PUBLISH_LAG).timer();
        double secondsBefore = lag.totalTime(TimeUnit.SECONDS);

        relay.publishPending();

        double waited = lag.totalTime(TimeUnit.SECONDS) - secondsBefore;
        assertTrue(waited >= WAITED_SECONDS && waited < WAITED_SECONDS + 10,
                "el lag cuenta desde que la fila volvio a quedar pendiente: " + waited + " s");
    }

    @Test
    @DisplayName("C.15 - tras publicar con exito marca published_at")
    void marksPublishedAfterSuccess() {
        String eventId = append("HOLD_CREATED");
        assertNull(publishedAtOf(eventId), "nace pendiente");

        relay.publishPending();

        assertNotNull(publishedAtOf(eventId), "published_at se escribe recien cuando el transporte confirmo");
    }

    @Test
    @DisplayName("C.16 - si falla el envio se corta el lote: nada posterior sale antes que la fila que fallo")
    void aTransportFailureStopsTheBatch() {
        String ok = append("HOLD_CREATED");
        String roto = append("HOLD_INCREASED");
        String posterior = append("HOLD_CONFIRMED");
        recorder().failFor(roto);
        double before = publishCount(PublishResult.TRANSIENT_FAILURE);

        int published = relay.publishPending();

        assertEquals(1, published);
        assertEquals(before + 1, publishCount(PublishResult.TRANSIENT_FAILURE));
        assertEquals(List.of(ok), recorder().publishedEventIds());
        assertNull(publishedAtOf(roto), "la fila que fallo queda pendiente, no se pierde");
        assertNull(publishedAtOf(posterior), "la posterior espera: publicarla primero desordenaria la clave");

        recorder().recover();
        relay.publishPending();
        assertEquals(List.of(ok, roto, posterior), recorder().publishedEventIds(), "al recuperarse sale en orden");
    }

    @Test
    @DisplayName("C.16b - una fila sin topico frena solo su clave; las demas claves siguen saliendo")
    void anUnroutableRowBlocksOnlyItsKey() {
        String otherKey = "stu-1234:crs-14";
        String unroutable = insertRaw("AGGREGATE_REMOVED", otherKey);
        String sameKeyAfter = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, otherKey);
        String otherKeyAfter = append("HOLD_CREATED");
        double before = publishCount(PublishResult.UNROUTABLE);

        int published = relay.publishPending();

        assertEquals(1, published);
        assertEquals(before + 1, publishCount(PublishResult.UNROUTABLE), "la fila sin topico se cuenta una vez");
        assertEquals(List.of(otherKeyAfter), recorder().publishedEventIds());
        assertNull(publishedAtOf(unroutable), "no se marca como publicada algo que no salio");
        assertNull(publishedAtOf(sameKeyAfter), "su clave queda frenada para no desordenarla");
    }

    @Test
    @DisplayName("C.16c - un evento que el broker rechaza siempre frena solo su clave; las demas siguen")
    void aRowTheBrokerAlwaysRejectsBlocksOnlyItsKey() {
        String otherKey = "stu-1234:crs-14";
        String rejected = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, otherKey);
        String sameKeyAfter = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, otherKey);
        String otherKeyAfter = append("HOLD_CREATED");
        recorder().rejectFor(rejected);
        double before = publishCount(PublishResult.REJECTED);

        int published = relay.publishPending();
        assertEquals(before + 1, publishCount(PublishResult.REJECTED), "el rechazo se cuenta una vez");

        assertEquals(1, published, "un mensaje roto no puede frenar a todo el servicio");
        assertEquals(List.of(otherKeyAfter), recorder().publishedEventIds());
        assertNull(publishedAtOf(rejected), "sigue pendiente: no se pierde, y no se vuelve a mandar");
        assertNull(publishedAtOf(sameKeyAfter), "su clave queda frenada para no desordenarla");
    }

    @Test
    @DisplayName("C.21 - si otra instancia tiene el lock del relay, esta corrida no publica nada")
    void anotherInstanceHoldingTheLockSkipsTheRun() throws Exception {
        String eventId = append("HOLD_CREATED");

        try (Connection otherInstance = dataSource.getConnection()) {
            assertEquals(1, lockCall(otherInstance, "SELECT GET_LOCK(?, 0)"), "la otra instancia toma el lock");

            assertEquals(0, relay.publishPending(), "dos relays a la vez podrian desordenar una clave");
            assertTrue(recorder().getSent().isEmpty());
            assertNull(publishedAtOf(eventId));

            lockCall(otherInstance, "SELECT RELEASE_LOCK(?)");
        }

        assertEquals(1, relay.publishPending(), "liberado el lock, la corrida siguiente publica");
        assertEquals(List.of(eventId), recorder().publishedEventIds());
    }

    @Test
    @DisplayName("C.21b - el relay suelta el lock al terminar la corrida")
    void theRelayReleasesTheLockAfterItsRun() throws Exception {
        append("HOLD_CREATED");
        relay.publishPending();

        try (Connection otherInstance = dataSource.getConnection()) {
            assertEquals(1, lockCall(otherInstance, "SELECT GET_LOCK(?, 0)"),
                    "si el relay no lo soltara, ninguna otra instancia podria volver a correr");
            lockCall(otherInstance, "SELECT RELEASE_LOCK(?)");
        }
    }

    private static int lockCall(Connection connection, String sql) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, OutboxRelayLock.LOCK_NAME);
            try (ResultSet result = statement.executeQuery()) {
                result.next();
                return result.getInt(1);
            }
        }
    }

    @Test
    @DisplayName("C.16e - con mas filas frenadas que el tamano del lote, las demas claves siguen saliendo")
    void blockedRowsDoNotStarveTheOtherKeys() {
        String blockedKey = "stu-1234:crs-14";
        String rejected = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, blockedKey);
        insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, blockedKey);
        insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, blockedKey);
        String first = append("HOLD_CREATED");
        String second = append("HOLD_INCREASED");
        String third = append("HOLD_CONFIRMED");
        recorder().rejectFor(rejected);
        int originalBatchSize = messagingProperties.getRelayBatchSize();
        messagingProperties.setRelayBatchSize(2);
        try {
            int published = relay.publishPending();

            assertEquals(2, published, "las filas frenadas no ocupan el lote: sale un lote completo de otras claves");
            assertEquals(List.of(first, second), recorder().publishedEventIds());

            relay.publishPending();
            assertEquals(List.of(first, second, third), recorder().publishedEventIds(),
                    "la corrida siguiente retoma, aunque la clave frenada siga al frente de la cola");
            assertNull(publishedAtOf(rejected), "la fila rechazada sigue pendiente");
        } finally {
            messagingProperties.setRelayBatchSize(originalBatchSize);
        }
    }

    @Test
    @DisplayName("C.16d - si publica pero no puede marcar, corta el lote y la reenvia en la corrida siguiente")
    void aMarkingFailureStopsTheBatchAndResendsTheRow() {
        String first = append("HOLD_CREATED");
        String second = append("HOLD_INCREASED");
        doThrow(new IllegalStateException("lock wait timeout"))
                .doCallRealMethod()
                .when(publicationRecorder).markPublished(any(), any());
        double before = publishCount(PublishResult.MARK_FAILED);

        int published = relay.publishPending();

        assertEquals(0, published, "no cuenta como publicada una fila que no quedo marcada");
        assertEquals(before + 1, publishCount(PublishResult.MARK_FAILED));
        assertEquals(List.of(first), recorder().publishedEventIds(), "con la base fallando no sigue el lote");
        assertNull(publishedAtOf(first));
        assertNull(publishedAtOf(second));

        doCallRealMethod().when(publicationRecorder).markPublished(any(), any());
        relay.publishPending();

        assertEquals(List.of(first, first, second), recorder().publishedEventIds(),
                "at-least-once: la primera sale dos veces con el mismo eventId y el consumidor la descarta");
        assertNotNull(publishedAtOf(first));
        assertNotNull(publishedAtOf(second));
    }

    @Test
    @DisplayName("Tandas - las claves distintas salen todas antes de la primera espera; una clave nunca tiene "
            + "dos eventos sin confirmar")
    void eachWaveSendsOneRowPerKeyAndWaitsForAllOfThem() {
        String a1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        String b1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);
        String a2 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        String c1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_C);
        String b2 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);

        int published = relay.publishPending();

        assertEquals(5, published);
        assertEquals(List.of("send:" + a1, "send:" + b1, "send:" + c1, "await:" + a1, "await:" + b1,
                        "await:" + c1, "send:" + a2, "send:" + b2, "await:" + a2, "await:" + b2),
                recorder().calls(),
                "la segunda fila de una clave sale recien en la tanda siguiente, con la primera ya confirmada");
        for (String eventId : List.of(a1, b1, a2, c1, b2)) {
            assertNotNull(publishedAtOf(eventId), eventId);
        }
    }

    @Test
    @DisplayName("Tandas - un rechazo en medio de la tanda marca las demas, frena su clave y su fila siguiente no sale")
    void aRejectionInsideAWaveBlocksOnlyItsKey() {
        String a1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        String b1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);
        String b2 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);
        String c1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_C);
        recorder().rejectConfirmationFor(b1);
        double before = publishCount(PublishResult.REJECTED);

        int published = relay.publishPending();

        assertEquals(2, published);
        assertEquals(before + 1, publishCount(PublishResult.REJECTED));
        assertEquals(List.of(a1, c1), recorder().publishedEventIds());
        assertTrue(recorder().calls().stream().noneMatch(call -> call.equals("send:" + b2)),
                "la fila siguiente de la clave rechazada no sale: desordenaria la clave");
        assertNull(publishedAtOf(b1));
        assertNull(publishedAtOf(b2));
        assertNotNull(publishedAtOf(a1));
        assertNotNull(publishedAtOf(c1));
    }

    @Test
    @DisplayName("Tandas - una falla del transporte en medio de la tanda marca las confirmadas y corta el lote")
    void aTransportFailureInsideAWaveMarksTheConfirmedRowsAndStops() {
        String a1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        String b1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);
        String c1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_C);
        String a2 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        recorder().failConfirmationFor(b1);
        double before = publishCount(PublishResult.TRANSIENT_FAILURE);

        int published = relay.publishPending();

        assertEquals(2, published, "las que el broker confirmo ya salieron: se marcan igual");
        assertEquals(before + 1, publishCount(PublishResult.TRANSIENT_FAILURE));
        assertEquals(List.of(a1, c1), recorder().publishedEventIds());
        assertTrue(recorder().calls().stream().noneMatch(call -> call.equals("send:" + a2)),
                "con el transporte caido no sale otra tanda");
        assertNull(publishedAtOf(b1));
        assertNull(publishedAtOf(a2));

        recorder().recover();
        recorder().clear();
        relay.publishPending();
        assertEquals(List.of(b1, a2), recorder().publishedEventIds(), "al recuperarse sale lo pendiente");
    }

    @Test
    @DisplayName("Tandas - si no se puede marcar una tanda, se corta el lote y la tanda entera sale de nuevo")
    void aMarkingFailureOfAWaveResendsTheWholeWave() {
        String a1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        String b1 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_B);
        String a2 = insertRaw(AggregateTopicResolver.AGGREGATE_COIN_HOLD, KEY_A);
        doThrow(new IllegalStateException("lock wait timeout"))
                .doCallRealMethod()
                .when(publicationRecorder).markPublished(any(), any());
        double before = publishCount(PublishResult.MARK_FAILED);

        int published = relay.publishPending();

        assertEquals(0, published);
        assertEquals(before + 2, publishCount(PublishResult.MARK_FAILED), "una por cada fila de la tanda");
        assertTrue(recorder().calls().stream().noneMatch(call -> call.equals("send:" + a2)),
                "con la base fallando no sale otra tanda");
        assertNull(publishedAtOf(a1));
        assertNull(publishedAtOf(b1));

        doCallRealMethod().when(publicationRecorder).markPublished(any(), any());
        relay.publishPending();

        assertEquals(List.of(a1, b1, a1, b1, a2), recorder().publishedEventIds(),
                "at-least-once: la tanda sale dos veces con los mismos eventId y el consumidor la descarta");
        assertNotNull(publishedAtOf(a2));
    }

    private String insertRaw(String aggregateType, String partitionKey) {
        String eventId = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO outbox_events (event_id, organization_id, aggregate_type, aggregate_id, "
                        + "partition_key, "
                        + "event_type, payload, created_user, last_updated_user, is_active) "
                        + "VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', ?, 'acc-2', ?, 'HOLD_CREATED', ?, ?, ?, TRUE)",
                eventId, aggregateType, partitionKey, PAYLOAD,
                SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID);
        return eventId;
    }

    @Test
    @DisplayName("C.17 - la fila que no se pudo publicar se retoma en el ciclo siguiente, con el mismo eventId")
    void pendingRowIsRetriedWithTheSameEventId() {
        String eventId = append("HOLD_CREATED");
        recorder().failFor(eventId);

        relay.publishPending();
        assertNull(publishedAtOf(eventId));
        assertTrue(recorder().getSent().isEmpty());

        recorder().recover();
        int published = relay.publishPending();

        assertEquals(1, published);
        assertEquals(List.of(eventId), recorder().publishedEventIds(),
                "el eventId se reusa tal cual: si el relay lo regenerara, romperia la idempotencia rio abajo");
        assertNotNull(publishedAtOf(eventId));
    }

    @Test
    @DisplayName("Reenvio - una respuesta rearmada vuelve a salir con el mismo eventId y el mismo payload")
    void rearmedReplyIsPublishedAgainWithTheSameEventId() {
        String eventId = append("HOLD_CREATED");
        relay.publishPending();
        recorder().clear();

        transactionTemplate.executeWithoutResult(status -> outboxEventPort.resend(new OutboxMessage(
                eventId, AggregateTopicResolver.AGGREGATE_COIN_HOLD, "acc-1",
                PARTITION_KEY, "HOLD_CREATED", PAYLOAD)));
        int published = relay.publishPending();

        assertEquals(1, published);
        assertEquals(List.of(eventId), recorder().publishedEventIds(),
                "es la misma respuesta: el receptor que ya la proceso la descarta por eventId");
        assertEquals(PAYLOAD, recorder().getSent().get(0).envelope().getPayload());
        assertNotNull(publishedAtOf(eventId), "queda marcada otra vez y no se reenvia en cada corrida");
    }

    @Test
    @DisplayName("C.18 - el sobre lleva los seis campos de contratos-kafka v3 y la organizacion de la fila")
    void envelopeCarriesOnlyTheSixAgreedFieldsAndTheOrganization() {
        String eventId = append("HOLD_CREATED");

        relay.publishPending();

        EventEnvelope envelope = recorder().getSent().get(0).envelope();
        assertEquals(eventId, envelope.getEventId());
        assertEquals("HOLD_CREATED", envelope.getEventType());
        assertEquals(1, envelope.getEventVersion(), "contratos-kafka v3: eventVersion es siempre 1");
        assertEquals("tema-08-accounting-service", envelope.getProducer());
        assertEquals(PAYLOAD, envelope.getPayload());
        assertNotNull(envelope.getTimestamp(), "el timestamp sale de la fecha de creacion de la fila");
        assertEquals(TestOrganizations.TEST_ORGANIZATION_ID, envelope.getOrganizationId(),
                "la organizacion de la fila, la misma del header: Motor la lee del sobre (#351)");

        List<String> campos = Arrays.stream(EventEnvelope.class.getDeclaredFields())
                .filter(f -> !Modifier.isStatic(f.getModifiers()))
                .map(Field::getName)
                .sorted()
                .toList();
        assertEquals(List.of("eventId", "eventType", "eventVersion", "organizationId", "payload", "producer",
                "timestamp"), campos,
                "ningun campo interno de la tabla puede filtrarse al sobre");
    }

    @Test
    @DisplayName("C.19/C.20 - resuelve el topico por aggregate y usa partition_key como key del mensaje")
    void resolvesTopicAndUsesPartitionKey() {
        append("HOLD_CREATED");

        relay.publishPending();

        RecordingEventPublisher.Sent sent = recorder().getSent().get(0);
        assertEquals("accounting.events", sent.topic(), "contratos-kafka v3: un unico topico por dominio");
        assertEquals(PARTITION_KEY, sent.partitionKey());
    }

    @Test
    @DisplayName("Traza - cada fila sale con la traza del trabajo que la escribio, y el relay no la deja en el hilo")
    void publishesEachRowWithTheTraceThatWroteIt() {
        TraceContext.Scope writing = TraceContext.open(TRACEPARENT);
        String traced;
        try (writing) {
            traced = append("HOLD_CREATED");
        }
        String untraced = append("HOLD_INCREASED");

        try (LogCapture captured = LogCapture.start(OutboxRelay.class, Level.INFO)) {
            relay.publishPending();

            List<RecordingEventPublisher.Sent> sent = recorder().getSent();
            assertEquals(List.of(traced, untraced), recorder().publishedEventIds());
            assertEquals(TRACEPARENT, sent.get(0).traceparent(), "la traza tiene que llegar al transporte");
            assertNull(sent.get(1).traceparent(), "una fila sin traza no hereda la de la anterior");
            LogCapture.Line line = captured.lines(Level.INFO).stream()
                    .filter(l -> l.message().contains(traced)).findFirst().orElseThrow();
            assertEquals(TRACE_ID, line.traceId(), "la linea de la publicacion se puede seguir hasta su origen");
        }
        assertTrue(TraceContext.current().isEmpty(), "el relay corre en un hilo del scheduler: no deja la traza");
    }

    @Test
    @DisplayName("Sin transporte configurado el relay no publica nada y las filas quedan pendientes")
    void withoutTransportNothingIsPublished() {
        String eventId = append("HOLD_CREATED");
        recorder().failFor(eventId);

        relay.publishPending();

        assertNull(publishedAtOf(eventId),
                "preferimos acumular filas antes que fingir que se publicaron");
    }
}
