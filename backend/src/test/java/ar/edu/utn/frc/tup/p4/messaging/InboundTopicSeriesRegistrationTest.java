package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundTopicSeriesRegistration;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Las series de cada topico existen en 0 desde el arranque (#511, OBS-06). */
class InboundTopicSeriesRegistrationTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    @Test
    @DisplayName("registra entrada y DLT de los topicos con handler, y solo DLT de courses.events")
    void registersEveryTopicTheListenersRead() {
        InboundEventDispatcher dispatcher = mock(InboundEventDispatcher.class);
        when(dispatcher.subscribedTopics())
                .thenReturn(new String[] {"accounting.events", "challenges.events", "market.events"});

        new InboundTopicSeriesRegistration(new MessagingMetrics(registry), dispatcher, "courses.events")
                .registerSeries();

        for (String topic : new String[] {"accounting.events", "challenges.events", "market.events"}) {
            assertEquals(0, registry.get("accounting.messaging.inbound").tag("topic", topic)
                    .tag("result", "failed").counter().count());
        }
        for (String topic : new String[] {"accounting.events", "challenges.events", "market.events",
            "courses.events"}) {
            assertEquals(0, registry.get("accounting.messaging.dlt").tag("topic", topic)
                    .tag("reason", "retries_exhausted").counter().count());
        }
        assertTrue(registry.find("accounting.messaging.inbound").tag("topic", "courses.events").counters()
                .isEmpty(), "courses.events tiene su listener propio, que no cuenta la entrada");
    }
}
