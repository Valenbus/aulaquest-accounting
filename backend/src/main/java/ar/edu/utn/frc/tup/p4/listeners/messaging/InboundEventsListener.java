package ar.edu.utn.frc.tup.p4.listeners.messaging;

import ar.edu.utn.frc.tup.p4.exceptions.messaging.HandlerDisabledException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics.InboundResult;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

// Apagado por defecto (accounting.messaging.consumers-enabled): conectarlo
// empieza a confirmar offsets en el bus compartido. Hereda de
// KafkaMessagingConfig el grupo del servicio, el offset por registro despues
// del commit, los 3 intentos con 2000 ms y el DLT. courses.events y
// challenges.events no pasan por aca: tienen su propio listener
// (CoursesEventsListener y ChallengeEventsListener). challenges.events salio
// en #440: cada mensaje puede esperar a Cursos por PAR-12 y frenaba a los
// comandos de Mercado que caian en el mismo hilo.
/**
 * Listener de accounting.events y market.events, un container por topico:
 * entrega cada mensaje al despacho comun.
 */
@Component
@ConditionalOnProperty(name = "accounting.messaging.consumers-enabled", havingValue = "true")
public class InboundEventsListener {

    /** Despacho comun por topico y eventType. */
    private final InboundEventDispatcher dispatcher;

    /** Cuenta el resultado de cada mensaje. */
    private final MessagingMetrics metrics;

    /**
     * Crea el listener y exige al menos un handler activo fuera de
     * challenges.events: Spring Kafka no arranca un listener sin topicos.
     * @param inboundDispatcher despacho comun
     * @param messagingMetrics metricas de mensajeria
     */
    public InboundEventsListener(InboundEventDispatcher inboundDispatcher, MessagingMetrics messagingMetrics) {
        if (inboundDispatcher.sharedTopics().length == 0) {
            throw new IllegalStateException("accounting.messaging.consumers-enabled=true but no "
                    + "InboundEventHandler of accounting.events or market.events is active: "
                    + "enable at least one domain flag");
        }
        this.dispatcher = inboundDispatcher;
        this.metrics = messagingMetrics;
    }

    /**
     * Recibe un mensaje de accounting.events (o de otro topico con handler que
     * no sea market.events ni challenges.events).
     * @param record mensaje como llego, clave y valor en texto plano
     */
    // idIsGroup=false: sin eso el id pasaria a ser el grupo de consumidores.
    // Un fallo tecnico se cuenta en cada intento: con 3 intentos, suma 3.
    // concurrency: un hilo por particion, hasta
    // MessagingProperties.inboundConcurrency.
    // autoStartup: un topico sin handler no se consume (sus eventos no se
    // confirman antes de que exista quien los procese).
    @KafkaListener(id = "accounting-inbound", idIsGroup = false,
            topics = "#{@inboundEventDispatcher.commonTopics()}",
            autoStartup = "#{@inboundEventDispatcher.hasCommonTopics()}",
            concurrency = "${accounting.messaging.inbound-concurrency:3}")
    public void onMessage(ConsumerRecord<String, String> record) {
        dispatch(dispatcher, metrics, record);
    }

    /**
     * Recibe un mensaje de market.events, en hilos propios.
     * @param record mensaje como llego, clave y valor en texto plano
     */
    // MSG-02: la compra de vidas espera a Cursos por PAR-12 (hasta 14 s por
    // mensaje) y, en el mismo container, frenaba a los comandos de hold de
    // accounting.events que caian en su hilo. Es el mismo arreglo que #440 hizo
    // con challenges.events: mismo despacho, mismo grupo, otro container.
    @KafkaListener(id = "accounting-market", idIsGroup = false,
            topics = "#{T(ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic).MARKET_EVENTS.topicName()}",
            autoStartup = "#{@inboundEventDispatcher.handles("
                    + "T(ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic).MARKET_EVENTS.topicName())}",
            concurrency = "${accounting.messaging.market-concurrency:3}")
    public void onMarketMessage(ConsumerRecord<String, String> record) {
        dispatch(dispatcher, metrics, record);
    }

    /**
     * Despacha un mensaje y cuenta su resultado. Lo comparten el listener
     * comun y el de challenges.events.
     * @param dispatcher despacho comun
     * @param metrics metricas de mensajeria
     * @param record mensaje como llego
     */
    public static void dispatch(InboundEventDispatcher dispatcher, MessagingMetrics metrics,
                                ConsumerRecord<String, String> record) {
        InboundResult result = InboundResult.FAILED;
        try {
            boolean handled = dispatcher.dispatch(record.topic(), record.key(), record.value(),
                    InboundEventDispatcher.organizationHeader(record));
            result = handled ? InboundResult.HANDLED : InboundResult.IGNORED;
        } catch (MalformedInboundEventException e) {
            result = InboundResult.MALFORMED;
            throw e;
        } catch (HandlerDisabledException e) {
            result = InboundResult.REJECTED;
            metrics.disabled(e.getEventType());
            throw e;
        } finally {
            metrics.inbound(record.topic(), result);
        }
    }
}
