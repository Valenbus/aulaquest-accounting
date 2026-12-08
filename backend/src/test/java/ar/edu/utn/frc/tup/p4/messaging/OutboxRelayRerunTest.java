package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayLock;
import ar.edu.utn.frc.tup.p4.services.messaging.TopicResolver;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.Pageable;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Corridas del relay que se piden mientras otra esta en marcha (tpi-market#358):
 * el scheduler y OutboxRelayTrigger llaman al mismo relay. El pedido que llega
 * durante una corrida no se pierde: la corrida en marcha vuelve a empezar al
 * terminar. El pedido se simula llamando al relay desde adentro de la corrida,
 * que es lo que ve el relay cuando lo llama otro hilo mientras corre.
 */
class OutboxRelayRerunTest {

    private static final String TOPIC = "accounting.events";
    private static final String KEY = "stu-1:crs-14";

    private final JpaOutboxEventRepository repository = mock(JpaOutboxEventRepository.class);
    private final TopicResolver topics = mock(TopicResolver.class);
    @SuppressWarnings("unchecked")
    private final ObjectProvider<EventPublisher> publisherProvider = mock(ObjectProvider.class);
    private final OutboxPublicationRecorder recorder = mock(OutboxPublicationRecorder.class);
    private final OutboxRelayLock lock = mock(OutboxRelayLock.class);
    private final EventPublisher publisher = mock(EventPublisher.class);

    private final OutboxRelay relay = new OutboxRelay(repository, topics, publisherProvider, recorder,
            new MessagingProperties(), lock, new MessagingMetrics(new SimpleMeterRegistry()));

    private static OutboxEventEntity row(long id) {
        return OutboxEventEntity.builder()
                .id(id)
                .eventId("evt-" + id)
                .organizationId(TestOrganizations.TEST_ORGANIZATION_ID)
                .aggregateType("COIN_HOLD")
                .aggregateId("acc-" + id)
                .partitionKey(KEY)
                .eventType("HOLD_CREATED")
                .payload("{\"hold_id\": \"h-" + id + "\"}")
                .createdDatetime(Instant.parse("2026-11-05T12:00:00Z"))
                .build();
    }

    @BeforeEach
    void setUp() {
        when(publisherProvider.getIfAvailable()).thenReturn(publisher);
        when(lock.tryAcquire()).thenAnswer(call -> Optional.of(mock(OutboxRelayLock.Held.class)));
        when(topics.resolve(anyString(), anyString())).thenReturn(TOPIC);
    }

    @Test
    @DisplayName("Sin pedidos durante la corrida, el relay corre una sola vez")
    void withoutRequestsDuringTheRunItRunsOnce() {
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenReturn(List.of());

        assertEquals(0, relay.publishPending());

        verify(repository, times(1)).findPendingAfter(eq(0L), any(Pageable.class));
    }

    @Test
    @DisplayName("Un pedido durante la corrida no espera al scheduler: la corrida vuelve a empezar y publica "
            + "la fila escrita mientras tanto")
    void aRequestDuringTheRunTriggersOneMoreRun() {
        AtomicInteger pages = new AtomicInteger();
        int[] concurrentResult = new int[1];
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenAnswer(call -> {
            if (pages.incrementAndGet() == 1) {
                // Otro llamado mientras esta corre: no corre en paralelo, solo lo anota.
                concurrentResult[0] = relay.publishPending();
                return List.of();
            }
            // La fila que se confirmo despues de que la primera corrida leyo su pagina.
            return pages.get() == 2 ? List.of(row(7)) : List.of();
        });
        when(repository.findPendingAfter(eq(7L), any(Pageable.class))).thenReturn(List.of());
        when(publisher.send(eq(TOPIC), eq(KEY), any()))
                .thenReturn(CompletableFuture.completedFuture(null));

        int published = relay.publishPending();

        assertEquals(0, concurrentResult[0], "the concurrent call never runs alongside");
        assertEquals(1, published, "the row written during the first run goes out in the second");
        verify(repository, times(2)).findPendingAfter(eq(0L), any(Pageable.class));
        verify(recorder).markPublished(eq(List.of(7L)), any());
    }

    @Test
    @DisplayName("Con un pedido en cada pasada, el llamado vuelve al llegar al tope y deja el pedido "
            + "para el proximo llamado")
    void requestsOnEveryPassStopAtTheCapAndStayPending() {
        AtomicInteger pages = new AtomicInteger();
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenAnswer(call -> {
            pages.incrementAndGet();
            // Un commit en cada pasada: sin tope, este llamado no volveria nunca.
            relay.publishPending();
            return List.of();
        });

        relay.publishPending();

        assertEquals(OutboxRelay.MAX_PASSES_PER_CALL, pages.get());

        // El pedido que quedo anotado lo toma el llamado siguiente, sin perderse.
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenAnswer(call -> {
            pages.incrementAndGet();
            return List.of();
        });
        relay.publishPending();

        assertEquals(OutboxRelay.MAX_PASSES_PER_CALL + 1, pages.get());
    }

    @Test
    @DisplayName("Si la corrida se corta por el transporte, no vuelve a correr aunque haya un pedido: "
            + "las filas salen en la corrida por tiempo")
    void aStoppedRunDoesNotRunAgain() {
        when(repository.findPendingAfter(eq(0L), any(Pageable.class))).thenReturn(List.of(row(1)));
        when(publisher.send(eq(TOPIC), eq(KEY), any())).thenAnswer(call -> {
            relay.publishPending();
            throw new EventPublicationException("evt-1", new IllegalStateException("broker caido"), true);
        });

        assertEquals(0, relay.publishPending());

        verify(repository, times(1)).findPendingAfter(eq(0L), any(Pageable.class));
    }

    @Test
    @DisplayName("Si otra instancia tiene el lock, un pedido durante la espera no deja al relay girando")
    void anotherInstanceHoldingTheLockEndsTheCall() {
        when(lock.tryAcquire()).thenReturn(Optional.empty());

        assertEquals(0, relay.publishPending());

        verify(lock, times(1)).tryAcquire();
    }
}
