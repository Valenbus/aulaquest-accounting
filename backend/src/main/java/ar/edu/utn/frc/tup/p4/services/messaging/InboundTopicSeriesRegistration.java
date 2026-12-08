package ar.edu.utn.frc.tup.p4.services.messaging;

import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * Al arrancar, registra en 0 los contadores de mensajes de entrada y de DLT
 * de cada topico que lee Accounting (#511, OBS-06). Los topicos salen de los
 * mismos lugares que usan los listeners: el despacho comun (que atiende el
 * listener comun y el de challenges.events) y la propiedad de courses.events,
 * cuyo listener propio no cuenta la entrada.
 */
@Component
public class InboundTopicSeriesRegistration {

    /** Contadores de mensajeria. */
    private final MessagingMetrics metrics;

    /** Despacho comun: sabe que topicos tienen handler. */
    private final InboundEventDispatcher dispatcher;

    /** courses.events tal como lo lee CoursesEventsListener. */
    private final String coursesTopic;

    /**
     * Crea el registro de series.
     * @param messagingMetrics contadores de mensajeria
     * @param inboundDispatcher despacho comun de los topicos con handler
     * @param courses topico de Cursos, el mismo placeholder del listener
     */
    public InboundTopicSeriesRegistration(MessagingMetrics messagingMetrics, InboundEventDispatcher inboundDispatcher,
                                          @Value("${accounting.messaging.courses-topic:courses.events}")
                                          String courses) {
        this.metrics = messagingMetrics;
        this.dispatcher = inboundDispatcher;
        this.coursesTopic = courses;
    }

    /** Registra las series una vez, con el contexto ya armado. */
    @EventListener(ApplicationReadyEvent.class)
    public void registerSeries() {
        metrics.registerTopics(List.of(dispatcher.subscribedTopics()), List.of(coursesTopic));
    }
}
