package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.listeners.messaging.InboundEventsListener;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.stereotype.Component;

// #440: challenges.events tiene listener propio. ChallengeEventsInboundHandler
// pide PAR-12 a Cursos antes de procesar (hasta 14 s con Cursos lento) y, en el
// listener comun, los comandos de hold de Mercado que caian en el mismo hilo
// esperaban detras. El ruteo sigue en InboundEventDispatcher y el grupo, el
// offset despues del commit, los reintentos y el DLT, en KafkaMessagingConfig.
/**
 * Listener de challenges.events: entrega cada mensaje de Motor al despacho
 * comun, en hilos propios.
 */
@Component
@ConditionalOnProperty(name = {"accounting.messaging.consumers-enabled", "app.challenges.resolver.enabled"},
        havingValue = "true")
public class ChallengeEventsListener {

    /** Despacho comun por topico y eventType. */
    private final InboundEventDispatcher dispatcher;

    /** Cuenta el resultado de cada mensaje. */
    private final MessagingMetrics metrics;

    /**
     * Crea el listener.
     * @param inboundDispatcher despacho comun
     * @param messagingMetrics metricas de mensajeria
     */
    public ChallengeEventsListener(InboundEventDispatcher inboundDispatcher, MessagingMetrics messagingMetrics) {
        this.dispatcher = inboundDispatcher;
        this.metrics = messagingMetrics;
    }

    /**
     * Recibe un mensaje de challenges.events.
     * @param record mensaje como llego, clave y valor en texto plano
     */
    // Mismo flag que ChallengeEventsInboundHandler: el topico siempre tiene handler.
    @KafkaListener(id = "accounting-challenges", idIsGroup = false,
            topics = "#{T(ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic).CHALLENGES_EVENTS.topicName()}",
            concurrency = "${accounting.messaging.challenges-concurrency:3}")
    public void onMessage(ConsumerRecord<String, String> record) {
        InboundEventsListener.dispatch(dispatcher, metrics, record);
    }
}
