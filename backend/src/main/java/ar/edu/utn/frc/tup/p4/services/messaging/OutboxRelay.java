package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.EventPublicationException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.UnroutableEventException;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.PublishResult;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

// Manda por tandas: cada tanda lleva la primera fila pendiente de cada clave
// de la pagina y espera las confirmaciones juntas; la fila siguiente de una
// clave va en la tanda siguiente. Asi una clave nunca tiene dos eventos sin
// confirmar, y nada sale antes que una fila anterior de su clave.
/**
 * Publica las filas pendientes del outbox en orden de id y marca published_at
 * recien cuando el broker confirmo. Transporte caido: corta la corrida. Fila
 * rota: frena solo su clave, y sus filas dejan de ocupar el lote, tambien en
 * las corridas siguientes mientras esa fila siga pendiente. At-least-once.
 */
@Component
@RequiredArgsConstructor
@Slf4j
// La corrida entera (pagina, tandas, esperas, marcado) es su proposito.
@SuppressWarnings("PMD.GodClass")
public class OutboxRelay {

    /**
     * Pasadas como maximo en un llamado, contando la primera: con commits
     * seguidos, el llamado vuelve igual y deja el pedido anotado.
     */
    public static final int MAX_PASSES_PER_CALL = 3;

    /** Bean del scheduler propio del relay (JOB-03), en MessagingSchedulingConfig. */
    public static final String SCHEDULER = "outboxRelayScheduler";

    /** Margen sobre el plazo del productor antes de dejar de esperar una confirmacion. */
    private static final long CONFIRMATION_GRACE_NANOS = TimeUnit.SECONDS.toNanos(1);

    /** Acceso Spring Data a la tabla de outbox. */
    private final JpaOutboxEventRepository outboxRepository;

    /** Tabla de ruteo que resuelve el topico de cada fila. */
    private final TopicResolver topicResolver;

    /** Transporte al bus. Si no hay ninguno configurado, no se publica. */
    private final ObjectProvider<EventPublisher> publisherProvider;

    /** Marca las filas publicadas, cada tanda en su propia transaccion. */
    private final OutboxPublicationRecorder recorder;

    /** Parametros del job. */
    private final MessagingProperties properties;

    /** Garantiza que corra un solo relay a la vez entre todas las instancias. */
    private final OutboxRelayLock relayLock;

    /** Cuenta el resultado de cada intento de publicar. */
    private final MessagingMetrics metrics;

    // B16: una fila que reintentar no arregla (el broker la rechaza para siempre,
    // o no tiene topico) frena su clave entre corridas, no solo en la suya: si no,
    // salia otra vez 250 ms despues, con un CRITICAL cada vez. La clave se suelta
    // sola cuando esa fila deja de estar pendiente (por ejemplo, un operador la
    // marca). Vive en memoria y en cada instancia: al reiniciar, o si el lock pasa
    // a otra instancia, la fila se intenta una vez mas. Un permiso o una
    // credencial que faltan no llegan aca: son del transporte (KafkaEventPublisher).
    /** Filas frenadas entre corridas, por id, con su clave. */
    private final Map<Long, String> parkedRows = new ConcurrentHashMap<>();

    /** Evita repetir el aviso de "sin transporte" en cada corrida. */
    private final AtomicBoolean missingPublisherReported = new AtomicBoolean();

    /** true mientras corre el relay en esta instancia (por tiempo o por un commit). */
    private final AtomicBoolean running = new AtomicBoolean();

    /** true si alguien pidio una corrida mientras otra estaba en marcha. */
    private final AtomicBoolean rerunRequested = new AtomicBoolean();

    /** Estado de una corrida del relay. */
    private static final class Run {
        /** Filas que la corrida quiere publicar como maximo. */
        private final int batchSize;
        /** Claves frenadas en esta corrida. */
        private final Set<String> blockedKeys = new HashSet<>();
        /** Ultimo id recorrido: la pagina siguiente arranca despues. */
        private long lastId;
        /** Filas publicadas y marcadas. */
        private int published;
        /** true si el transporte o la base fallaron y hay que cortar. */
        private boolean stopped;
        /** Lock tomado por la corrida; null mientras no lo tiene. */
        private OutboxRelayLock.Held lock;

        /**
         * Arranca una corrida vacia.
         * @param maxRows filas a publicar como maximo
         */
        Run(int maxRows) {
            this.batchSize = maxRows;
        }

        /**
         * Indica si la corrida tiene que seguir buscando filas.
         * @return true mientras no se corto ni se completo el lote
         */
        boolean wantsMore() {
            return !stopped && published < batchSize;
        }

        /**
         * Filas que todavia entran en el lote.
         * @return el tamano maximo de la tanda siguiente
         */
        int room() {
            return batchSize - published;
        }
    }

    /**
     * Una fila mandada al broker, con la confirmacion pendiente.
     * @param row fila del outbox
     * @param topic topico al que salio
     * @param confirmation se completa con el ack del broker
     */
    private record InFlight(OutboxEventEntity row, String topic, CompletableFuture<Void> confirmation) {
    }

    // Lo llaman el scheduler y OutboxRelayTrigger (despues de un commit). Si uno
    // llega mientras el otro corre, no se pierde: la corrida en marcha vuelve a
    // empezar al terminar, porque una fila escrita a mitad de corrida puede no
    // haber entrado en su pagina. El pedido se anota antes de intentar correr:
    // si la corrida en marcha ya miro el pedido, este hilo encuentra el relay
    // libre y corre el.
    // Con commits seguidos, el que tiene el relay no vuelve nunca: ocuparia un
    // hilo del scheduler y todas las pasadas irian en un solo span (revision de
    // tpi-accounting#455). Por eso hay un tope de pasadas por llamado; al
    // llegar, el pedido queda anotado y lo toma el proximo commit o el polling.
    /**
     * Publica el proximo lote de filas pendientes, y otro mas si mientras tanto
     * se pidio una corrida, hasta {@value #MAX_PASSES_PER_CALL} pasadas. Sin
     * transporte, o con el relay tomado por otra instancia, no hace nada.
     * @return cantidad de filas publicadas y marcadas por este llamado
     */
    @Scheduled(fixedDelayString = "${accounting.messaging.relay-fixed-delay:250}", scheduler = SCHEDULER)
    public int publishPending() {
        EventPublisher publisher = publisherProvider.getIfAvailable();
        if (publisher == null) {
            if (missingPublisherReported.compareAndSet(false, true)) {
                log.error("CRITICAL: no hay transporte configurado; el outbox acumula filas sin publicar");
            }
            return 0;
        }
        missingPublisherReported.set(false);
        rerunRequested.set(true);
        int published = 0;
        int passes = 0;
        while (rerunRequested.get() && passes < MAX_PASSES_PER_CALL && running.compareAndSet(false, true)) {
            Run run;
            try {
                rerunRequested.set(false);
                run = runOnce(publisher);
                published += run.published;
                passes++;
            } finally {
                running.set(false);
            }
            if (run.stopped) {
                // Transporte o base fallando: volver a correr ya solo suma esperas.
                // Las filas siguen pendientes y las toma la corrida por tiempo.
                break;
            }
        }
        if (passes == MAX_PASSES_PER_CALL && rerunRequested.get()) {
            log.debug("Tope de {} pasadas del relay en un llamado; el pedido pendiente sale en el "
                    + "proximo commit o en la corrida por tiempo", MAX_PASSES_PER_CALL);
        }
        return published;
    }

    private Run runOnce(EventPublisher publisher) {
        Run run = new Run(properties.getRelayBatchSize());
        Optional<OutboxRelayLock.Held> lock = relayLock.tryAcquire();
        if (lock.isEmpty()) {
            return run;
        }
        OutboxRelayLock.Held held = lock.get();
        try (held) {
            run.lock = held;
            publishBatch(publisher, run);
        }
        return run;
    }

    private void publishBatch(EventPublisher publisher, Run run) {
        while (run.wantsMore()) {
            List<OutboxEventEntity> page = nextPage(run);
            if (page.isEmpty()) {
                break;
            }
            // Si la corrida termina a mitad de pagina, la corrida siguiente arranca de cero.
            run.lastId = page.get(page.size() - 1).getId();
            publishPage(publisher, page, run);
        }
    }

    private List<OutboxEventEntity> nextPage(Run run) {
        run.blockedKeys.addAll(parkedKeys());
        PageRequest page = PageRequest.of(0, run.batchSize);
        return run.blockedKeys.isEmpty()
                ? outboxRepository.findPendingAfter(run.lastId, page)
                : outboxRepository.findPendingAfterExcluding(run.lastId, run.blockedKeys, page);
    }

    /**
     * Las claves de las filas frenadas que siguen pendientes; suelta las demas.
     * @return claves que no pueden salir; vacia sin consultar si no hay ninguna
     */
    private Collection<String> parkedKeys() {
        if (parkedRows.isEmpty()) {
            return List.of();
        }
        // Solo se sueltan las que se consultaron: una que otro hilo frene mientras
        // tanto queda frenada.
        List<Long> checked = List.copyOf(parkedRows.keySet());
        Set<Long> stillPending = new HashSet<>(outboxRepository.findPendingIds(checked));
        checked.stream().filter(id -> !stillPending.contains(id)).forEach(parkedRows::remove);
        return List.copyOf(parkedRows.values());
    }

    // Una cola por clave de la pagina: se crea una vez por clave, no por fila.
    @SuppressWarnings("PMD.AvoidInstantiatingObjectsInLoops")
    private void publishPage(EventPublisher publisher, List<OutboxEventEntity> page, Run run) {
        Map<String, Deque<OutboxEventEntity>> pendingByKey = new LinkedHashMap<>();
        for (OutboxEventEntity row : page) {
            pendingByKey.computeIfAbsent(row.getPartitionKey(), key -> new ArrayDeque<>()).add(row);
        }
        while (run.wantsMore() && !pendingByKey.isEmpty()) {
            List<OutboxEventEntity> wave = nextWave(pendingByKey, run);
            if (wave.isEmpty() || !keepLockAlive(run)) {
                return;
            }
            publishWave(publisher, wave, run);
        }
    }

    // Revision de #540: la sesion del lock queda quieta toda la corrida y su
    // wait_timeout cubre una sola tanda. Si ya no responde, el lock puede estar
    // perdido y otra instancia corriendo: se corta, las filas quedan pendientes.
    private static boolean keepLockAlive(Run run) {
        try {
            run.lock.keepAlive();
            return true;
        } catch (SQLException e) {
            log.warn("La sesion del lock del relay no responde; se corta la corrida", e);
            run.stopped = true;
            return false;
        }
    }

    /**
     * La primera fila pendiente de cada clave no frenada, hasta llenar el lote.
     * @param pendingByKey filas de la pagina todavia sin mandar, por clave y en orden
     * @param run corrida en curso: claves frenadas y lugar en el lote
     * @return la tanda siguiente; vacia si no queda ninguna clave sin frenar
     */
    private static List<OutboxEventEntity> nextWave(Map<String, Deque<OutboxEventEntity>> pendingByKey, Run run) {
        List<OutboxEventEntity> wave = new ArrayList<>();
        Iterator<Map.Entry<String, Deque<OutboxEventEntity>>> keys = pendingByKey.entrySet().iterator();
        while (keys.hasNext() && wave.size() < run.room()) {
            Map.Entry<String, Deque<OutboxEventEntity>> key = keys.next();
            if (run.blockedKeys.contains(key.getKey())) {
                keys.remove();
                continue;
            }
            wave.add(key.getValue().poll());
            if (key.getValue().isEmpty()) {
                keys.remove();
            }
        }
        return wave;
    }

    private void publishWave(EventPublisher publisher, List<OutboxEventEntity> wave, Run run) {
        List<InFlight> inFlight = new ArrayList<>();
        for (OutboxEventEntity row : wave) {
            if (run.stopped) {
                // Transporte caido: mandar el resto solo sumaria esperas.
                // Lo ya mandado se espera igual.
                break;
            }
            InFlight sent = send(publisher, row, run);
            if (sent != null) {
                inFlight.add(sent);
            }
        }
        List<InFlight> confirmed = awaitConfirmations(inFlight, run);
        if (!confirmed.isEmpty()) {
            markPublished(confirmed, run);
        }
    }

    // Se abre en el hilo del relay, nunca en el callback de la confirmacion,
    // que corre en el hilo del productor. Una fila sin traza se publica sin
    // traza, no con la de esta corrida.
    /**
     * El contexto de la fila: la traza de sus logs y del header traceparent.
     * @param row fila del outbox
     * @return el contexto abierto, que se cierra con try-with-resources
     */
    private static TraceContext.Scope rowContext(OutboxEventEntity row) {
        return TraceContext.openOnly(row.getTraceparent());
    }

    // La organizacion de la fila tambien: KafkaEventPublisher la manda como
    // header organization_id.
    private InFlight send(EventPublisher publisher, OutboxEventEntity row, Run run) {
        TraceContext.Scope context = rowContext(row);
        try (context) {
            OrganizationContext.Scope organization;
            try {
                organization = organizationContext(row);
            } catch (IllegalArgumentException | IllegalStateException e) {
                // MSG-09: una organizacion invalida (por ejemplo, una correccion a mano) no
                // se arregla reintentando. Frena su clave, como una fila sin topico, en vez
                // de cortar la corrida y reenviar lo ya mandado de la tanda.
                log.error("CRITICAL: evento {} sin organizacion valida; se frena la clave {} hasta "
                        + "corregir la fila", row.getEventId(), row.getPartitionKey(), e);
                metrics.outboxPublish(PublishResult.UNROUTABLE);
                park(row, run);
                return null;
            }
            try (organization) {
                return sendInOrganization(publisher, row, run);
            }
        }
    }

    private InFlight sendInOrganization(EventPublisher publisher, OutboxEventEntity row, Run run) {
        String topic;
        try {
            topic = topicResolver.resolve(row.getAggregateType(), row.getEventType());
        } catch (UnroutableEventException e) {
            // No se arregla reintentando: frena solo su clave para no desordenarla.
            log.error("CRITICAL: evento {} sin topico; se frena la clave {} hasta corregir el ruteo",
                    row.getEventId(), row.getPartitionKey(), e);
            metrics.outboxPublish(PublishResult.UNROUTABLE);
            park(row, run);
            return null;
        }
        try {
            return new InFlight(row, topic, publisher.send(topic, row.getPartitionKey(), envelopeOf(row)));
        } catch (RuntimeException e) {
            failed(row, e, run);
            return null;
        }
    }

    private static OrganizationContext.Scope organizationContext(OutboxEventEntity row) {
        if (row.getOrganizationId() != null) {
            return OrganizationContext.open(row.getOrganizationId());
        }
        if (AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG.equals(row.getAggregateType())
                && OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE.equals(row.getEventType())) {
            return OrganizationContext.withoutOrganization();
        }
        throw new IllegalStateException("Outbox event has no organization");
    }

    // Las que fallaron frenan su clave o cortan el lote; las demas se marcan
    // igual, porque ya salieron. Si se agota el plazo o llega una interrupcion,
    // las que siguen sin confirmar se avisan juntas y se reintentan despues.
    /**
     * Espera las confirmaciones de la tanda, con un mismo plazo para todas.
     * @param inFlight filas de la tanda que salieron
     * @param run corrida en curso: claves frenadas y corte del lote
     * @return las filas que el broker confirmo, para marcarlas
     */
    private List<InFlight> awaitConfirmations(List<InFlight> inFlight, Run run) {
        // MSG-03: el productor descarta la fila a los publishTimeoutSeconds
        // (delivery.timeout.ms, KafkaMessagingConfig). El margen deja que
        // responda el antes de que el relay deje de esperar, asi una fila no
        // queda en el buffer mientras se reintenta.
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(properties.getPublishTimeoutSeconds())
                + CONFIRMATION_GRACE_NANOS;
        List<InFlight> confirmed = new ArrayList<>();
        List<String> unconfirmed = new ArrayList<>();
        boolean gaveUp = false;
        for (InFlight sent : inFlight) {
            if (gaveUp && !sent.confirmation().isDone()) {
                unconfirmed.add(sent.row().getEventId());
                continue;
            }
            Throwable failure = await(sent, deadline);
            if (failure == null) {
                confirmed.add(sent);
            } else if (failure instanceof TimeoutException || failure instanceof InterruptedException) {
                gaveUp = true;
                unconfirmed.add(sent.row().getEventId());
            } else {
                TraceContext.Scope context = rowContext(sent.row());
                try (context) {
                    failed(sent.row(), failure, run);
                }
            }
        }
        if (!unconfirmed.isEmpty()) {
            // Transporte caido o lento: una sola linea por tanda, no una por fila.
            log.warn("Eventos {} sin confirmacion del broker en {} s; se corta el lote y se reintentan "
                    + "en la proxima corrida", unconfirmed, properties.getPublishTimeoutSeconds());
            unconfirmed.forEach(eventId -> metrics.outboxPublish(PublishResult.TRANSIENT_FAILURE));
            run.stopped = true;
        }
        return confirmed;
    }

    /**
     * Espera una confirmacion hasta el plazo comun.
     * @param sent fila mandada, con su confirmacion pendiente
     * @param deadline plazo comun de la tanda, en System.nanoTime
     * @return null si el broker confirmo; si no, la causa: TimeoutException o
     *         InterruptedException si no se llego a saber, o la falla del envio
     */
    private static Throwable await(InFlight sent, long deadline) {
        try {
            // Una confirmacion ya completa se lee aunque el plazo se haya agotado.
            sent.confirmation().get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            return null;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return e;
        } catch (TimeoutException e) {
            return e;
        } catch (ExecutionException e) {
            return e.getCause() == null ? e : e.getCause();
        }
    }

    private void failed(OutboxEventEntity row, Throwable failure, Run run) {
        if (failure instanceof EventPublicationException publication && publication.isTransientFailure()) {
            // Transporte caido: seguir con el lote solo sumaria esperas.
            log.warn("Evento {} de tipo {} no se pudo publicar; se corta el lote y se reintenta "
                    + "en la proxima corrida", row.getEventId(), row.getEventType(), failure);
            metrics.outboxPublish(PublishResult.TRANSIENT_FAILURE);
            run.stopped = true;
            return;
        }
        log.error("CRITICAL: el broker rechaza el evento {} de tipo {} y reintentar no lo arregla; "
                + "no se vuelve a mandar, la clave {} queda frenada mientras esa fila siga pendiente "
                + "(o hasta reiniciar el servicio, que la intenta una vez mas) y las demas siguen",
                row.getEventId(), row.getEventType(), row.getPartitionKey(), failure);
        metrics.outboxPublish(PublishResult.REJECTED);
        park(row, run);
    }

    private void park(OutboxEventEntity row, Run run) {
        run.blockedKeys.add(row.getPartitionKey());
        parkedRows.put(row.getId(), row.getPartitionKey());
    }

    private void markPublished(List<InFlight> confirmed, Run run) {
        // One clock reading: published_at and the lag are the same moment.
        Instant publishedAt = Instant.now();
        List<Long> ids = confirmed.stream().map(sent -> sent.row().getId()).toList();
        // Las confirmadas ya salieron: una interrupcion mientras se esperaba no
        // tiene que hacer fallar el marcado (el pool rechaza pedir una conexion
        // con el hilo interrumpido). Se apaga solo para marcar y se restaura.
        boolean interrupted = Thread.interrupted();
        try {
            recorder.markPublished(ids, publishedAt);
        } catch (RuntimeException e) {
            // Los eventos ya salieron. Si no se marcan, la proxima corrida los reenvia y el
            // consumidor los descarta por eventId. Se corta porque la base esta fallando.
            for (InFlight sent : confirmed) {
                TraceContext.Scope context = rowContext(sent.row());
                try (context) {
                    log.error("Evento {} publicado pero no se pudo marcar published_at; se va a reenviar "
                            + "como duplicado y se corta el lote", sent.row().getEventId(), e);
                    metrics.outboxPublish(PublishResult.MARK_FAILED);
                }
            }
            run.stopped = true;
            return;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        for (InFlight sent : confirmed) {
            OutboxEventEntity row = sent.row();
            TraceContext.Scope context = rowContext(row);
            try (context) {
                metrics.outboxPublish(PublishResult.PUBLISHED);
                // MSG-08: desde que la fila quedo pendiente (alta o rearmado
                // de un reenvio), no desde su alta.
                metrics.outboxPublishLag(Duration.between(pendingSince(row), publishedAt));
                log.info("Evento {} de tipo {} publicado en {}", row.getEventId(), row.getEventType(),
                        sent.topic());
            }
        }
        run.published += confirmed.size();
    }

    // Una fila leida de la base trae pending_since_datetime (lo pone MySQL);
    // una armada a mano en un test, solo la de alta.
    private static Instant pendingSince(OutboxEventEntity row) {
        return row.getPendingSinceDatetime() != null ? row.getPendingSinceDatetime() : row.getCreatedDatetime();
    }

    private EventEnvelope envelopeOf(OutboxEventEntity row) {
        return EventEnvelope.builder()
                .eventId(row.getEventId())
                .eventType(row.getEventType())
                .eventVersion(EventEnvelope.EVENT_VERSION)
                .timestamp(row.getCreatedDatetime().atOffset(ZoneOffset.UTC))
                .producer(properties.getProducer())
                .payload(row.getPayload())
                .organizationId(row.getOrganizationId())
                .build();
    }
}
