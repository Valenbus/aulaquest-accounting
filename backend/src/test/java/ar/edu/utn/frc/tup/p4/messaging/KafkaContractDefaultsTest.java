package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.KafkaTopicCheck;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Valores por defecto que fija contratos-kafka v3 (Skill Hub, Tema 11). Sin
 * contexto de Spring: son los que rigen si nadie configura otra cosa.
 */
class KafkaContractDefaultsTest {

    private final MessagingProperties properties = new MessagingProperties();

    @Test
    @DisplayName("El producer tiene el formato tema-XX-service-name")
    void producerFollowsTheContractFormat() {
        assertEquals("tema-08-accounting-service", properties.getProducer());
    }

    @Test
    @DisplayName("El grupo de consumidores tiene el formato tema-XX-service-group")
    void consumerGroupFollowsTheContractFormat() {
        assertEquals("tema-08-accounting-service-group", properties.getConsumerGroupId());
    }

    @Test
    @DisplayName("3 intentos con FixedBackOff de 2000 ms y despues <topico>.DLT")
    void retryPolicyFollowsTheContract() {
        assertEquals(3L, properties.getRetryMaxAttempts());
        assertEquals(2000L, properties.getRetryBackoffMillis());
        assertEquals(".DLT", properties.getDeadLetterSuffix());
    }

    @Test
    @DisplayName("El chequeo de topicos pide accounting.events y su DLT")
    void topicCheckExpectsTheDomainTopicAndItsDeadLetterTopic() {
        KafkaTopicCheck check = new KafkaTopicCheck(null, properties);

        assertEquals(List.of("accounting.events", "accounting.events.DLT"), check.expectedTopics());
    }
}
