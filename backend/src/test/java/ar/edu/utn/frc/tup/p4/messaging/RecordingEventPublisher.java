package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Transporte de mentira: anota lo que se publico y puede fallar a pedido.
 *
 * <p>Permite probar toda la logica del relay sin broker: el orden, el sobre,
 * el topico, la key, el aislamiento del fallo por fila y el reintento. La
 * confirmacion de cada envio se resuelve recien cuando el relay la espera,
 * asi {@link #calls()} muestra en que orden mando y espero.</p>
 */
public class RecordingEventPublisher implements EventPublisher {

    /** Lo que el broker confirmo, en orden de confirmacion. */
    private final List<Sent> sent = new CopyOnWriteArrayList<>();

    /** "send:eventId" y "await:eventId", en el orden en que el relay los hizo. */
    private final List<String> calls = new CopyOnWriteArrayList<>();

    /** eventIds que fallan al mandar, como si el broker estuviera caido. */
    private final Set<String> failing = ConcurrentHashMap.newKeySet();

    /** eventIds que el broker rechaza al mandar, como un mensaje demasiado grande. */
    private final Set<String> rejected = ConcurrentHashMap.newKeySet();

    /** eventIds que salen pero cuya confirmacion falla por el transporte. */
    private final Set<String> failingLater = ConcurrentHashMap.newKeySet();

    /** eventIds que salen pero el broker termina rechazando. */
    private final Set<String> rejectedLater = ConcurrentHashMap.newKeySet();

    @Override
    public CompletableFuture<Void> send(String topic, String partitionKey, EventEnvelope envelope) {
        String eventId = envelope.getEventId();
        if (failing.contains(eventId)) {
            throw new EventPublicationException(eventId, new IllegalStateException("broker caido"), true);
        }
        if (rejected.contains(eventId)) {
            throw new EventPublicationException(eventId, new IllegalStateException("mensaje rechazado"), false);
        }
        calls.add("send:" + eventId);
        return new Confirmation(new Sent(topic, partitionKey, envelope, TraceContext.current().orElse(null)));
    }

    /** Hace que mandar ese eventId falle, como si el broker estuviera caido. */
    public void failFor(String eventId) {
        failing.add(eventId);
    }

    /** Hace que el broker rechace siempre ese eventId al mandarlo: reintentar no lo arregla. */
    public void rejectFor(String eventId) {
        rejected.add(eventId);
    }

    /** El eventId sale, pero su confirmacion no llega: falla del transporte. */
    public void failConfirmationFor(String eventId) {
        failingLater.add(eventId);
    }

    /** El eventId sale, pero el broker lo termina rechazando: falla de la fila. */
    public void rejectConfirmationFor(String eventId) {
        rejectedLater.add(eventId);
    }

    /** Vuelve a dejar el transporte sano. */
    public void recover() {
        failing.clear();
        rejected.clear();
        failingLater.clear();
        rejectedLater.clear();
    }

    /** Borra lo registrado, sin tocar los fallos configurados. */
    public void clear() {
        sent.clear();
        calls.clear();
    }

    /** Lo confirmado hasta ahora, en orden. */
    public List<Sent> getSent() {
        return List.copyOf(sent);
    }

    /** Los eventIds confirmados hasta ahora, en orden. */
    public List<String> publishedEventIds() {
        return sent.stream().map(s -> s.envelope().getEventId()).toList();
    }

    /** Envios y esperas del relay, en orden: "send:eventId" o "await:eventId". */
    public List<String> calls() {
        return List.copyOf(calls);
    }

    /**
     * Un mensaje que salio al bus.
     *
     * @param topic topico destino
     * @param partitionKey key del mensaje
     * @param envelope sobre publicado
     * @param traceparent traza vigente al mandarlo, la que el transporte real manda como header
     */
    public record Sent(String topic, String partitionKey, EventEnvelope envelope, String traceparent) {
    }

    /** Confirmacion que se resuelve cuando el relay la espera. */
    private final class Confirmation extends CompletableFuture<Void> {

        /** El mensaje que se confirma. */
        private final Sent message;

        Confirmation(Sent sentMessage) {
            this.message = sentMessage;
        }

        @Override
        public Void get(long timeout, TimeUnit unit)
                throws InterruptedException, ExecutionException, TimeoutException {
            String eventId = message.envelope().getEventId();
            if (!isDone()) {
                calls.add("await:" + eventId);
                if (failingLater.contains(eventId)) {
                    completeExceptionally(new EventPublicationException(eventId,
                            new IllegalStateException("sin ack del broker"), true));
                } else if (rejectedLater.contains(eventId)) {
                    completeExceptionally(new EventPublicationException(eventId,
                            new IllegalStateException("mensaje rechazado"), false));
                } else {
                    sent.add(message);
                    complete(null);
                }
            }
            return super.get(timeout, unit);
        }
    }
}
