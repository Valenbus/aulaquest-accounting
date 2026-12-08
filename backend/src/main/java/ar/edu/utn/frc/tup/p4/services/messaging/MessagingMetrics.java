package ar.edu.utn.frc.tup.p4.services.messaging;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.util.Collection;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Metricas de mensajeria, expuestas en /actuator/prometheus. Nombres
 * accounting.messaging.* y tags de pocos valores (convencion del plan de
 * Bruno, S5). Que mide cada una y su consulta: persona-8-handoff.md, seccion 11.
 */
@Component
public class MessagingMetrics {

    /** Filas del outbox sin publicar. */
    public static final String OUTBOX_PENDING = "accounting.messaging.outbox.pending";

    /** Segundos que lleva esperando la fila sin publicar mas vieja. */
    public static final String OUTBOX_OLDEST_PENDING_AGE = "accounting.messaging.outbox.oldest.pending.age";

    /** Resultado de cada intento del relay de publicar una fila. */
    public static final String OUTBOX_PUBLISH = "accounting.messaging.outbox.publish";

    /** Tiempo entre que se escribe una fila del outbox y queda marcada como publicada. */
    public static final String OUTBOX_PUBLISH_LAG = "accounting.messaging.outbox.publish.lag";

    /** Resultado de cada mensaje que entra por el listener comun. */
    public static final String INBOUND_MESSAGES = "accounting.messaging.inbound";

    /** Mensajes que ya se habian procesado: registerIfAbsent devolvio 0. */
    public static final String INBOUND_DUPLICATE = "accounting.messaging.inbound.duplicate";

    /** Comandos propios que llegaron con su handler apagado por flag. */
    public static final String INBOUND_DISABLED = "accounting.messaging.inbound.disabled";

    /** Mensajes mandados a un Dead Letter Topic. */
    public static final String DEAD_LETTER = "accounting.messaging.dlt";

    /** Corridas de la limpieza del outbox por resultado (JOB-01). */
    public static final String OUTBOX_CLEANUP = "accounting.messaging.outbox.cleanup";

    /** Valor del tag event_type cuando el mensaje no trae uno. */
    private static final String UNKNOWN = "unknown";

    /**
     * Limites del histograma del lag, para sacar percentiles en Grafana.
     * Rodean la cadencia del relay (1 s) y lo que tardaba antes (5 s).
     */
    private static final Duration[] LAG_BUCKETS = {
        Duration.ofMillis(100), Duration.ofMillis(250), Duration.ofMillis(500),
        Duration.ofSeconds(1), Duration.ofSeconds(2), Duration.ofSeconds(3),
        Duration.ofSeconds(5), Duration.ofSeconds(10), Duration.ofSeconds(30),
        Duration.ofSeconds(60)
    };

    /** Como termino una corrida de la limpieza del outbox. */
    public enum CleanupResult {
        /** Borro todo lo vencido, o no habia nada. */
        COMPLETED,
        /** Una tanda fallo: lo ya borrado queda borrado y la corrida siguiente sigue. */
        FAILED
    }

    /** Resultado de intentar publicar una fila del outbox. */
    public enum PublishResult {
        /** Salio y quedo marcada. */
        PUBLISHED,
        /** El transporte fallo: se corta el lote y se reintenta despues. */
        TRANSIENT_FAILURE,
        /** El broker la rechaza siempre: se frena su clave. */
        REJECTED,
        /** No tiene topico: se frena su clave. */
        UNROUTABLE,
        /** Salio pero no se pudo marcar published_at: se va a reenviar. */
        MARK_FAILED
    }

    /** Resultado de un mensaje en el listener comun. */
    public enum InboundResult {
        /** Lo proceso su handler. */
        HANDLED,
        /** Ningun handler atiende su eventType: se confirma sin procesar. */
        IGNORED,
        /** Lo atendemos pero llego mal formado: va al DLT sin reintentos. */
        MALFORMED,
        /** Comando propio con el handler apagado por flag: al DLT sin reintentos. */
        REJECTED,
        /** Fallo tecnico: se reintenta, y agotados los intentos va al DLT. */
        FAILED
    }

    /** Por que un mensaje termino en el Dead Letter Topic. */
    public enum DeadLetterReason {
        /** Llego mal formado. */
        MALFORMED,
        /** Fallo en todos los intentos. */
        RETRIES_EXHAUSTED,
        /** Bien formado, pero rechazado de forma definitiva: no se reintenta. */
        REJECTED
    }

    /** Registro de Micrometer de la aplicacion. */
    private final MeterRegistry registry;

    /** Gauge de filas pendientes; lo actualiza OutboxBacklogMetricsJob. */
    private final AtomicLong pendingRows = new AtomicLong();

    /** Gauge de antiguedad; lo actualiza OutboxBacklogMetricsJob. */
    private final AtomicLong oldestPendingAgeSeconds = new AtomicLong();

    /** Lag de publicacion; existe desde el arranque, aunque no salga nada. */
    private final Timer publishLagTimer;

    /**
     * Registra los gauges, el lag del outbox y cada resultado del relay en 0:
     * sin la serie, increase() no ve la primera fila rechazada de cada pod. Los
     * contadores por topico se registran con registerTopics; duplicate, que va
     * por eventType, se crea al primer uso.
     * @param meterRegistry registro de Micrometer de la aplicacion
     */
    public MessagingMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        Gauge.builder(OUTBOX_PENDING, pendingRows, AtomicLong::get)
                .description("Outbox rows not yet published")
                .register(registry);
        Gauge.builder(OUTBOX_OLDEST_PENDING_AGE, oldestPendingAgeSeconds, AtomicLong::get)
                .description("Seconds the oldest unpublished outbox row has been waiting; 0 when there is none")
                .baseUnit("seconds")
                .register(registry);
        publishLagTimer = Timer.builder(OUTBOX_PUBLISH_LAG)
                .description("Time from writing an outbox row until it is marked as published")
                .serviceLevelObjectives(LAG_BUCKETS)
                .register(registry);
        for (PublishResult result : PublishResult.values()) {
            publishCounter(result);
        }
        for (CleanupResult result : CleanupResult.values()) {
            cleanupCounter(result);
        }
    }

    /**
     * Registra en 0 los contadores de cada topico que lee Accounting, para
     * que increase() vea el primer mensaje al DLT de cada pod.
     * @param sharedTopics topicos del listener comun: mensajes de entrada y DLT
     * @param ownListenerTopics topicos con listener propio: solo DLT
     */
    public void registerTopics(Collection<String> sharedTopics, Collection<String> ownListenerTopics) {
        for (String topic : sharedTopics) {
            for (InboundResult result : InboundResult.values()) {
                inboundCounter(topic, result);
            }
            registerDeadLetters(topic);
        }
        for (String topic : ownListenerTopics) {
            registerDeadLetters(topic);
        }
    }

    private void registerDeadLetters(String topic) {
        for (DeadLetterReason reason : DeadLetterReason.values()) {
            deadLetterCounter(topic, reason);
        }
    }

    /**
     * Cuenta una corrida de la limpieza del outbox.
     * @param result como termino
     */
    public void outboxCleanup(CleanupResult result) {
        cleanupCounter(result).increment();
    }

    private Counter cleanupCounter(CleanupResult result) {
        return Counter.builder(OUTBOX_CLEANUP)
                .description("Outbox cleanup runs by result")
                .tag("result", tag(result))
                .register(registry);
    }

    /**
     * Cuenta un intento del relay de publicar una fila.
     * @param result como termino el intento
     */
    public void outboxPublish(PublishResult result) {
        publishCounter(result).increment();
    }

    private Counter publishCounter(PublishResult result) {
        return Counter.builder(OUTBOX_PUBLISH)
                .description("Outbox relay publication attempts by result")
                .tag("result", tag(result))
                .register(registry);
    }

    /**
     * Registra cuanto espero una fila desde que se escribio hasta que salio.
     * Micrometer descarta un valor negativo, que solo puede venir de relojes
     * desfasados entre la base y la JVM.
     * @param lag desde created_datetime hasta su published_at
     */
    public void outboxPublishLag(Duration lag) {
        publishLagTimer.record(lag);
    }

    /**
     * Cuenta un mensaje del listener comun.
     * @param topic topico del que llego
     * @param result como termino
     */
    public void inbound(String topic, InboundResult result) {
        inboundCounter(topic, result).increment();
    }

    private Counter inboundCounter(String topic, InboundResult result) {
        return Counter.builder(INBOUND_MESSAGES)
                .description("Messages received by the topic listeners by topic and result")
                .tag("topic", topic)
                .tag("result", tag(result))
                .register(registry);
    }

    /**
     * Cuenta un mensaje que ya se habia procesado.
     * @param eventType eventType con el que se registro
     */
    public void duplicate(String eventType) {
        Counter.builder(INBOUND_DUPLICATE)
                .description("Messages already processed (registerIfAbsent returned 0) by event type")
                .tag("event_type", eventType == null ? UNKNOWN : eventType)
                .register(registry)
                .increment();
    }

    /**
     * Cuenta un comando propio que llego con su handler apagado por flag.
     * @param eventType tipo del catalogo OwnedInboundTypes, nunca uno sin filtrar
     */
    public void disabled(String eventType) {
        Counter.builder(INBOUND_DISABLED)
                .description("Own commands received while their handler is disabled by flag, by event type")
                .tag("event_type", eventType)
                .register(registry)
                .increment();
    }

    /**
     * Cuenta un mensaje que se mando al Dead Letter Topic.
     * @param topic topico original del mensaje
     * @param reason por que termino en el DLT
     */
    public void deadLetter(String topic, DeadLetterReason reason) {
        deadLetterCounter(topic, reason).increment();
    }

    private Counter deadLetterCounter(String topic, DeadLetterReason reason) {
        return Counter.builder(DEAD_LETTER)
                .description("Messages sent to a dead letter topic by original topic and reason")
                .tag("topic", topic)
                .tag("reason", tag(reason))
                .register(registry);
    }

    /**
     * Actualiza los gauges del outbox.
     * @param rows filas sin publicar
     * @param oldestAgeSeconds antiguedad de la mas vieja, 0 si no hay
     */
    public void outboxBacklog(long rows, long oldestAgeSeconds) {
        pendingRows.set(rows);
        oldestPendingAgeSeconds.set(oldestAgeSeconds);
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
