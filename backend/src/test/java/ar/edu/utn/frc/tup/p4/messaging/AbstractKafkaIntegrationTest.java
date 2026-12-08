package ar.edu.utn.frc.tup.p4.messaging;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * Base para los tests que necesitan un broker de Kafka real ademas de MySQL.
 *
 * <p>Se separa de {@link AbstractMessagingIntegrationTest} para que los tests que
 * solo tocan la base no paguen el arranque de un broker.</p>
 *
 * <p>La direccion del broker se inyecta con DynamicPropertySource y no con
 * ServiceConnection: Spring Boot 4 todavia no trae un ConnectionDetailsFactory
 * para la clase KafkaContainer de Testcontainers 2.x.</p>
 */
public abstract class AbstractKafkaIntegrationTest extends AbstractMessagingIntegrationTest {

    /** Broker KRaft real, la misma imagen que usa el docker-compose. */
    static final KafkaContainer KAFKA = new KafkaContainer(DockerImageName.parse("apache/kafka:4.1.0"))
            .withEnv("KAFKA_AUTO_CREATE_TOPICS_ENABLE", "true");

    static {
        KAFKA.start();
    }

    @DynamicPropertySource
    static void kafkaProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
    }
}
