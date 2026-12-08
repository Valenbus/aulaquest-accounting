package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.UnroutableEventException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayLock;
import ar.edu.utn.frc.tup.p4.services.messaging.TopicResolver;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * Los caminos del relay que contra MySQL real no se pueden forzar: arrancar sin
 * transporte y un publicador que falla con una excepcion que no es
 * EventPublicationException. OutboxRelayTest cubre el resto contra la base.
 */
class OutboxRelayFailurePathsTest {

    private static final String TOPIC = "accounting.events";
    private static final String BROKEN_KEY = "stu-1:crs-14";
    private static final String HEALTHY_KEY = "stu-2:crs-14";

    private final JpaOutboxEventRepository repository = mock(JpaOutboxEventRepository.class);
    private final TopicResolver topics = mock(TopicResolver.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<EventPublisher> publisherProvider = mock(ObjectProvider.class);
    private final OutboxPublicationRecorder recorder = mock(OutboxPublicationRecorder.class);
    private final OutboxRelayLock lock = mock(OutboxRelayLock.class);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final MessagingProperties properties = new MessagingProperties();

    private final OutboxRelay relay = new OutboxRelay(repository, topics, publisherProvider, recorder,
            properties, lock, new MessagingMetrics(registry));

    private static OutboxEventEntity row(long id, String key) {
        return OutboxEventEntity.builder()
                .id(id)
                .eventId("evt-" + id)
                .organizationId(TestOrganizations.TEST_ORGANIZATION_ID)
                .aggregateType("COIN_HOLD")
                .aggregateId("acc-" + id)
                .partitionKey(key)
                .eventType("HOLD_CREATED")
                .payload("{\"hold_id\": \"h-" + id + "\"}")
                .createdDatetime(Instant.parse("2026-10-13T12:00:00Z"))
                .build();
    }

    private double published(String result) {
        Counter counter = registry.find(MessagingMetrics.OUTBOX_PUBLISH).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("Sin transporte el relay no publica, no toma el lock y avisa CRITICAL una sola vez")
    void withoutTransportItWarnsOnceAndSkipsTheLock() {
        when(publisherProvider.getIfAvailable()).thenReturn(null);

        List<LogCapture.Line> errors;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            assertEquals(0, relay.publishPending());
            assertEquals(0, relay.publishPending());
            assertEquals(0, relay.publishPending());
            errors = log.lines(Level.ERROR);
        }

        assertEquals(1, errors.size(), "one CRITICAL line, not one every 5 seconds");
        assertTrue(errors.get(0).message().startsWith("CRITICAL: no hay transporte configurado"),
                errors.get(0).message());
        verifyNoInteractions(lock, repository);
    }

    @Test
    @DisplayName("Si el transporte aparece y vuelve a faltar, el aviso CRITICAL se repite")
    void theWarningIsArmedAgainOnceTheTransportComesBack() {
        EventPublisher publisher = mock(EventPublisher.class);
        when(publisherProvider.getIfAvailable()).thenReturn(null, publisher, null);
        when(lock.tryAcquire()).thenReturn(Optional.empty());

        List<LogCapture.Line> errors;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            relay.publishPending();
            relay.publishPending();
            relay.publishPending();
            errors = log.lines(Level.ERROR);
        }

        assertEquals(2, errors.size(), "a transport that goes missing again is a new incident");
    }

    @Test
    @DisplayName("Si otro nodo tiene el lock, la corrida se saltea sin leer el outbox")
    void anotherNodeHoldingTheLockSkipsTheRun() {
        when(publisherProvider.getIfAvailable()).thenReturn(mock(EventPublisher.class));
        when(lock.tryAcquire()).thenReturn(Optional.empty());

        assertEquals(0, relay.publishPending());

        verifyNoInteractions(repository);
    }

    @Test
    @DisplayName("A global catalog publication clears and restores any inherited organization scope")
    void globalCatalogDoesNotInheritAnOrganization() {
        EventPublisher publisher = mock(EventPublisher.class);
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(mock(OutboxRelayLock.Held.class)));
        String eventId = "event-global-catalog";
        OutboxEventEntity global = OutboxEventEntity.builder()
                .id(1L)
                .eventId(eventId)
                .organizationId(null)
                .aggregateType(AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG)
                .aggregateId("parameter-catalog")
                .partitionKey("T08_ACCOUNTING")
                .eventType(OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE)
                .payload("{}")
                .createdDatetime(Instant.parse("2026-10-13T12:00:00Z"))
                .build();
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenReturn(List.of(global));
        when(repository.findPendingAfter(eq(1L), any(Pageable.class))).thenReturn(List.of());
        when(topics.resolve(AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG,
                OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE)).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq("T08_ACCOUNTING"), any())).thenAnswer(invocation -> {
            assertEquals(Optional.empty(), OrganizationContext.current());
            return CompletableFuture.completedFuture(null);
        });

        try (OrganizationContext.Scope scope = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            assertEquals(1, relay.publishPending());
            assertEquals(Optional.of(TestOrganizations.TEST_ORGANIZATION_ID), OrganizationContext.current());
        }
    }

    @Test
    @DisplayName("Una excepcion inesperada del publicador rechaza la fila, frena su clave y las demas claves siguen")
    void unexpectedPublisherFailureBlocksOnlyThatKey() {
        EventPublisher publisher = mock(EventPublisher.class);
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(mock(OutboxRelayLock.Held.class)));
        OutboxEventEntity broken = row(1, BROKEN_KEY);
        OutboxEventEntity sameKey = row(2, BROKEN_KEY);
        OutboxEventEntity healthy = row(3, HEALTHY_KEY);
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenReturn(List.of(broken, sameKey, healthy));
        when(repository.findPendingAfterExcluding(anyLong(), eq(Set.of(BROKEN_KEY)), any(Pageable.class)))
                .thenReturn(List.of());
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any()))
                .thenThrow(new IllegalArgumentException("partition key is too long"));
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));

        int count;
        List<LogCapture.Line> errors;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            count = relay.publishPending();
            errors = log.lines(Level.ERROR);
        }

        assertEquals(1, count, "only the row of the healthy key goes out");
        verify(publisher).send(eq(TOPIC), eq(HEALTHY_KEY), any());
        verify(publisher, times(1)).send(eq(TOPIC), eq(BROKEN_KEY), any());
        verify(recorder).markPublished(eq(List.of(3L)), any(Instant.class));
        verifyNoMoreInteractions(recorder);
        assertEquals(1.0, published("rejected"), "the second row of the key is held back, not rejected again");
        assertEquals(1.0, published("published"));
        assertEquals(1, errors.size());
        assertTrue(errors.get(0).message().contains("evt-1") && errors.get(0).message().contains(BROKEN_KEY),
                errors.get(0).message());
    }

    @Test
    @DisplayName("Sin ack dentro del timeout la falla es transitoria: corta el lote y no marca la fila")
    void aConfirmationThatNeverArrivesStopsTheBatch() {
        properties.setPublishTimeoutSeconds(1);
        EventPublisher publisher = publisherFor(row(1, BROKEN_KEY), row(2, HEALTHY_KEY));
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(new CompletableFuture<>());
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));

        int count = relay.publishPending();

        assertEquals(1, count, "the row the broker confirmed is marked; the one without an ack is retried later");
        verify(recorder).markPublished(eq(List.of(2L)), any(Instant.class));
        verifyNoMoreInteractions(recorder);
        assertEquals(1.0, published("transient_failure"));
    }

    @Test
    @DisplayName("Una interrupcion mientras se espera el ack es transitoria y deja marcado el hilo")
    void interruptionWhileWaitingIsTransientAndRestoresTheFlag() {
        EventPublisher publisher = publisherFor(row(1, BROKEN_KEY));
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(new CompletableFuture<>());
        Thread.currentThread().interrupt();
        try {
            assertEquals(0, relay.publishPending());

            assertTrue(Thread.currentThread().isInterrupted(), "the scheduler has to see the interruption");
            verifyNoInteractions(recorder);
            assertEquals(1.0, published("transient_failure"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("Con una interrupcion, las filas ya confirmadas se marcan igual y el hilo queda interrumpido")
    void confirmedRowsAreMarkedEvenWhenInterrupted() {
        EventPublisher publisher = publisherFor(row(1, HEALTHY_KEY), row(2, BROKEN_KEY));
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(new CompletableFuture<>());
        AtomicBoolean interruptedWhileMarking = new AtomicBoolean(true);
        when(recorder.markPublished(any(), any())).thenAnswer(call -> {
            interruptedWhileMarking.set(Thread.currentThread().isInterrupted());
            return 1;
        });
        Thread.currentThread().interrupt();
        try {
            assertEquals(1, relay.publishPending(), "the confirmed row already went out: it is marked");

            verify(recorder).markPublished(eq(List.of(1L)), any(Instant.class));
            assertFalse(interruptedWhileMarking.get(), "the pool refuses a connection to an interrupted thread");
            assertTrue(Thread.currentThread().isInterrupted(), "the scheduler still has to see the interruption");
            assertEquals(1.0, published("transient_failure"));
        } finally {
            Thread.interrupted();
        }
    }

    @Test
    @DisplayName("Un ack que llega desde otro hilo dentro del plazo marca la fila; uno que llega despues, no")
    void acksFromAnotherThreadAreMarkedOnlyWithinTheDeadline() throws Exception {
        properties.setPublishTimeoutSeconds(1);
        EventPublisher publisher = publisherFor(row(1, HEALTHY_KEY), row(2, BROKEN_KEY));
        CompletableFuture<Void> early = new CompletableFuture<>();
        CompletableFuture<Void> late = new CompletableFuture<>();
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(early);
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(late);
        ScheduledExecutorService broker = Executors.newSingleThreadScheduledExecutor();
        try {
            broker.schedule(() -> early.complete(null), 200, TimeUnit.MILLISECONDS);
            // Despues del plazo (1 s) mas el margen que el relay le deja al productor (1 s).
            broker.schedule(() -> late.complete(null), 2500, TimeUnit.MILLISECONDS);

            assertEquals(1, relay.publishPending());

            verify(recorder).markPublished(eq(List.of(1L)), any(Instant.class));
            verifyNoMoreInteractions(recorder);
            assertEquals(1.0, published("transient_failure"), "the late ack is retried in the next run");
        } finally {
            broker.shutdownNow();
        }
    }

    private EventPublisher publisherFor(OutboxEventEntity... rows) {
        EventPublisher publisher = mock(EventPublisher.class);
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(mock(OutboxRelayLock.Held.class)));
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenReturn(List.of(rows));
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        return publisher;
    }

    /**
     * La falla tiene que salir de la corrida: un error del publicador no sirve,
     * porque el relay lo atrapa fila por fila y la corrida termina normal. Leer
     * el outbox no tiene esa red, asi que la excepcion llega hasta el try del lock.
     */
    @Test
    @DisplayName("El lock se suelta aunque la corrida termine con una excepcion")
    void theLockIsReleasedWhenTheRunThrows() {
        EventPublisher publisher = mock(EventPublisher.class);
        OutboxRelayLock.Held held = mock(OutboxRelayLock.Held.class);
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(held));
        when(repository.findPendingAfter(eq(0L), any(Pageable.class)))
                .thenThrow(new IllegalStateException("database down"));

        assertThrows(IllegalStateException.class, relay::publishPending);

        verify(held).close();
        verifyNoInteractions(publisher);
    }

    // B16: blockedKeys vivia en la corrida, asi que la fila rota se volvia a mandar en la
    // corrida siguiente (250 ms despues), con un CRITICAL cada vez. Tres corridas seguidas,
    // con una fila sana nueva en cada una, contra una tabla de pendientes en memoria.
    @Test
    @DisplayName("B16 - una fila que el broker rechaza para siempre no se vuelve a mandar en las corridas siguientes")
    void aPermanentlyRejectedRowIsNotSentAgain() {
        EventPublisher publisher = mock(EventPublisher.class);
        List<OutboxEventEntity> pending = pendingTable(row(1, BROKEN_KEY));
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(CompletableFuture.failedFuture(
                new EventPublicationException("evt-1", new RecordTooLargeException("too large"), false)));
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));

        List<LogCapture.Line> errors;
        int published = 0;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            for (long healthyId = 2; healthyId <= 4; healthyId++) {
                pending.add(row(healthyId, HEALTHY_KEY));
                published += runWith(publisher);
            }
            errors = log.lines(Level.ERROR);
        }

        assertEquals(3, published, "las otras claves se siguen publicando");
        verify(publisher, times(1)).send(eq(TOPIC), eq(BROKEN_KEY), any());
        assertEquals(1.0, published("rejected"), "el rechazo se cuenta una vez, no una por corrida");
        assertEquals(1, errors.size(), "un solo CRITICAL, no uno por corrida: " + errors);
        assertTrue(errors.get(0).message().startsWith("CRITICAL:") && errors.get(0).message().contains(BROKEN_KEY));
        assertEquals(List.of(1L), pending.stream().map(OutboxEventEntity::getId).toList(),
                "la fila rota queda pendiente: no se pierde ni se marca");
    }

    @Test
    @DisplayName("B16 - cuando la fila frenada deja de estar pendiente, su clave se suelta sin reiniciar")
    void theKeyIsReleasedOnceTheParkedRowIsNoLongerPending() {
        EventPublisher publisher = mock(EventPublisher.class);
        List<OutboxEventEntity> pending = pendingTable(row(1, BROKEN_KEY), row(2, BROKEN_KEY));
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq(BROKEN_KEY), any())).thenReturn(CompletableFuture.failedFuture(
                new EventPublicationException("evt-1", new RecordTooLargeException("too large"), false)),
                CompletableFuture.completedFuture(null));

        assertEquals(0, runWith(publisher));
        assertEquals(0, runWith(publisher), "la clave sigue frenada: la fila 2 espera detras de la 1");
        // Un operador resuelve la fila rota (por ejemplo, la marca): la clave vuelve a salir.
        pending.removeIf(row -> row.getId() == 1L);

        assertEquals(1, runWith(publisher));
        assertTrue(pending.isEmpty());
        verify(publisher, times(2)).send(eq(TOPIC), eq(BROKEN_KEY), any());
    }

    @Test
    @DisplayName("B16 - una fila sin topico tampoco se vuelve a intentar en las corridas siguientes")
    void anUnroutableRowIsNotRetriedEither() {
        EventPublisher publisher = mock(EventPublisher.class);
        OutboxEventEntity unroutable = row(1, BROKEN_KEY);
        unroutable.setEventType("UNKNOWN_EVENT");
        List<OutboxEventEntity> pending = pendingTable(unroutable);
        when(topics.resolve("COIN_HOLD", "UNKNOWN_EVENT"))
                .thenThrow(new UnroutableEventException("COIN_HOLD", "UNKNOWN_EVENT"));
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));

        List<LogCapture.Line> errors;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            for (long healthyId = 2; healthyId <= 4; healthyId++) {
                pending.add(row(healthyId, HEALTHY_KEY));
                runWith(publisher);
            }
            errors = log.lines(Level.ERROR);
        }

        verify(topics, times(1)).resolve("COIN_HOLD", "UNKNOWN_EVENT");
        assertEquals(1.0, published("unroutable"));
        assertEquals(1, errors.size(), "un solo CRITICAL, no uno por corrida: " + errors);
    }

    @Test
    @DisplayName("MSG-09: una fila con organizacion invalida frena solo su clave; la corrida sigue y las demas salen")
    void aRowWithAnInvalidOrganizationBlocksOnlyItsKey() {
        EventPublisher publisher = mock(EventPublisher.class);
        OutboxEventEntity broken = row(1, BROKEN_KEY);
        broken.setOrganizationId("not-a-uuid");
        List<OutboxEventEntity> pending = pendingTable(broken, row(2, HEALTHY_KEY));
        when(topics.resolve("COIN_HOLD", "HOLD_CREATED")).thenReturn(TOPIC);
        when(publisher.send(eq(TOPIC), eq(HEALTHY_KEY), any())).thenReturn(CompletableFuture.completedFuture(null));

        List<LogCapture.Line> errors;
        try (LogCapture log = LogCapture.start(OutboxRelay.class, Level.ERROR)) {
            assertEquals(1, runWith(publisher));
            pending.add(row(3, HEALTHY_KEY));
            runWith(publisher);
            errors = log.lines(Level.ERROR);
        }

        verify(publisher, never()).send(eq(TOPIC), eq(BROKEN_KEY), any());
        assertEquals(1.0, published("unroutable"));
        assertEquals(2.0, published("published"));
        assertEquals(1, errors.size(), "un solo CRITICAL, la clave queda frenada entre corridas: " + errors);
    }

    @Test
    @DisplayName("Revision de #540: si la sesion del lock no responde antes de una tanda, la corrida se corta sin mandar")
    void aDeadLockSessionStopsTheRunBeforeSending() throws java.sql.SQLException {
        EventPublisher publisher = mock(EventPublisher.class);
        pendingTable(row(1, HEALTHY_KEY));
        OutboxRelayLock.Held held = mock(OutboxRelayLock.Held.class);
        org.mockito.Mockito.doThrow(new java.sql.SQLException("Communications link failure")).when(held).keepAlive();
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(held));

        assertEquals(0, relay.publishPending());

        verify(publisher, never()).send(any(), any(), any());
        verify(held).close();
    }

    private int runWith(EventPublisher publisher) {
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenReturn(Optional.of(mock(OutboxRelayLock.Held.class)));
        return relay.publishPending();
    }

    /**
     * Las filas pendientes, como las ve el relay: las dos consultas leen de la lista y
     * marcar una fila publicada la saca.
     */
    @SuppressWarnings("unchecked")
    private List<OutboxEventEntity> pendingTable(OutboxEventEntity... rows) {
        List<OutboxEventEntity> pending = new CopyOnWriteArrayList<>(List.of(rows));
        when(repository.findPendingAfter(anyLong(), any(Pageable.class))).thenAnswer(call ->
                page(pending, call.getArgument(0), Set.of(), call.getArgument(1)));
        when(repository.findPendingAfterExcluding(anyLong(), any(), any(Pageable.class))).thenAnswer(call ->
                page(pending, call.getArgument(0), call.getArgument(1), call.getArgument(2)));
        when(repository.findPendingIds(any())).thenAnswer(call -> {
            Collection<Long> ids = call.getArgument(0);
            return pending.stream().map(OutboxEventEntity::getId).filter(ids::contains).toList();
        });
        when(recorder.markPublished(any(), any(Instant.class))).thenAnswer(call -> {
            Collection<Long> ids = call.getArgument(0);
            pending.removeIf(row -> ids.contains(row.getId()));
            return ids.size();
        });
        return pending;
    }

    private static List<OutboxEventEntity> page(List<OutboxEventEntity> pending, long afterId,
                                                Collection<String> excluded, Pageable page) {
        List<OutboxEventEntity> result = new ArrayList<>();
        for (OutboxEventEntity row : pending) {
            if (row.getId() > afterId && !excluded.contains(row.getPartitionKey())
                    && result.size() < page.getPageSize()) {
                result.add(row);
            }
        }
        return result;
    }
}
