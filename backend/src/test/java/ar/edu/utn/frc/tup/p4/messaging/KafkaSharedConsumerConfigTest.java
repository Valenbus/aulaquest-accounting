package ar.edu.utn.frc.tup.p4.messaging;

import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.MessageListenerContainer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Un listener como los que van a escribir personas 1 a 7: sin groupId propio,
 * solo con la configuracion comun. Tiene que consumir con el grupo del servicio
 * aunque el application.properties de test no declare nada de spring.kafka.
 */
class KafkaSharedConsumerConfigTest extends AbstractKafkaIntegrationTest {

    private static final String TOPIC = "accounting.pruebas.shared.commands";
    private static final String LISTENER_ID = "shared-config-listener";
    private static final String OWN_POLL_TOPIC = "accounting.pruebas.shared.own-poll";
    private static final String OWN_POLL_LISTENER_ID = "own-poll-listener";
    private static final String OWN_MAX_POLL_RECORDS = "7";

    /** Listener sin groupId: hereda todo de la configuracion comun. */
    @TestConfiguration
    static class SharedConfigListener {

        /** Mensajes recibidos, en orden. */
        private final BlockingQueue<String> received = new LinkedBlockingQueue<>();

        @Bean
        BlockingQueue<String> receivedMessages() {
            return received;
        }

        @KafkaListener(id = LISTENER_ID, idIsGroup = false, topics = TOPIC)
        void onMessage(String message) {
            received.add(message);
        }

        /** Fija su propio lote, como CoursesEventsListener. */
        @KafkaListener(id = OWN_POLL_LISTENER_ID, idIsGroup = false, topics = OWN_POLL_TOPIC,
                properties = "max.poll.records=" + OWN_MAX_POLL_RECORDS)
        void onOwnPollMessage(String message) {
            received.add(message);
        }
    }

    @Autowired
    private KafkaTemplate<String, String> kafkaTemplate;

    @Autowired
    private BlockingQueue<String> receivedMessages;

    @Autowired
    private KafkaListenerEndpointRegistry listenerRegistry;

    @Test
    @DisplayName("Un listener sin groupId usa el grupo del servicio y consume con la configuracion comun")
    void listenerWithoutGroupIdUsesTheServiceGroup() throws Exception {
        MessageListenerContainer container = listenerRegistry.getListenerContainer(LISTENER_ID);
        assertNotNull(container);
        assertEquals("tema-08-accounting-service-group", container.getGroupId(),
                "grupo propio con el formato tema-XX-service-group de contratos-kafka v3");
        assertEquals(StringDeserializer.class.getName(), container.getContainerProperties()
                        .getKafkaConsumerProperties().getProperty(ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG),
                "contratos-kafka v3: el mensaje se lee como texto plano");

        String marker = UUID.randomUUID().toString();
        kafkaTemplate.send(TOPIC, "stu:crs", marker);

        String message = receivedMessages.poll(60, TimeUnit.SECONDS);
        assertNotNull(message, "el listener tiene que recibir el mensaje");
        assertTrue(message.contains(marker));
    }

    @Test
    @DisplayName("Un listener sin lote propio lee 10 mensajes por vez; uno que fija el suyo lo conserva")
    void maxPollRecordsIsSharedUnlessTheListenerSetsItsOwn() {
        assertEquals("10", maxPollRecordsOf(LISTENER_ID),
                "lote comun: tiene que procesarse entero antes de max.poll.interval.ms");
        assertEquals(OWN_MAX_POLL_RECORDS, maxPollRecordsOf(OWN_POLL_LISTENER_ID),
                "la configuracion comun no pisa el lote de un listener que fija el suyo (courses.events)");
    }

    private String maxPollRecordsOf(String listenerId) {
        MessageListenerContainer container = listenerRegistry.getListenerContainer(listenerId);
        assertNotNull(container, listenerId);
        return container.getContainerProperties().getKafkaConsumerProperties()
                .getProperty(ConsumerConfig.MAX_POLL_RECORDS_CONFIG);
    }
}
