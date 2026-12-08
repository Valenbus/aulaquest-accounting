package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.CommonClientConfigs;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.config.SslConfigs;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.kafka.autoconfigure.KafkaConnectionDetails;
import org.springframework.boot.kafka.autoconfigure.KafkaProperties;
import org.springframework.boot.kafka.autoconfigure.SslBundleSslEngineFactory;
import org.springframework.boot.ssl.SslBundle;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;

/** MSG-07 and MSG-03: what the producers of the relay and the DLT are built with. */
class KafkaProducerConfigTest {

    private final KafkaProperties kafkaProperties = new KafkaProperties();
    private final MessagingProperties messaging = new MessagingProperties();

    /** Connection details as Spring Boot resolves them, with an SSL bundle. */
    private static KafkaConnectionDetails details(SslBundle bundle) {
        KafkaConnectionDetails.Configuration producer =
                KafkaConnectionDetails.Configuration.of(List.of("broker-1:9093"), bundle, "SSL");
        return new KafkaConnectionDetails() {
            @Override
            public List<String> getBootstrapServers() {
                return List.of("broker-1:9093");
            }

            @Override
            public KafkaConnectionDetails.Configuration getProducer() {
                return producer;
            }
        };
    }

    @Test
    @DisplayName("Revision de #540: el SSL bundle, el protocolo y los servidores de Boot llegan a los productores")
    void theSslBundleOfBootReachesTheProducers() {
        SslBundle bundle = mock(SslBundle.class);

        Map<String, Object> config = KafkaMessagingConfig.producerConfig(kafkaProperties, details(bundle), messaging);

        assertEquals(List.of("broker-1:9093"), config.get(ProducerConfig.BOOTSTRAP_SERVERS_CONFIG));
        assertEquals("SSL", config.get(CommonClientConfigs.SECURITY_PROTOCOL_CONFIG));
        assertEquals(SslBundleSslEngineFactory.class, config.get(SslConfigs.SSL_ENGINE_FACTORY_CLASS_CONFIG));
        assertSame(bundle, config.get(SslBundle.class.getName()));
    }

    @Test
    @DisplayName("Sin bundle no se fija ningun motor SSL")
    void withoutABundleNoSslEngineIsSet() {
        Map<String, Object> config = KafkaMessagingConfig.producerConfig(kafkaProperties, details(null), messaging);

        assertFalse(config.containsKey(SslConfigs.SSL_ENGINE_FACTORY_CLASS_CONFIG));
    }

    @Test
    @DisplayName("MSG-03: los plazos del productor son el timeout del relay, y el contrato no cambia")
    void theProducerTimeoutsAreTheRelayTimeout() {
        messaging.setPublishTimeoutSeconds(10);

        Map<String, Object> config = KafkaMessagingConfig.producerConfig(kafkaProperties, null, messaging);

        assertEquals(10_000, config.get(ProducerConfig.DELIVERY_TIMEOUT_MS_CONFIG));
        assertEquals(10_000, config.get(ProducerConfig.REQUEST_TIMEOUT_MS_CONFIG));
        assertEquals(10_000L, config.get(ProducerConfig.MAX_BLOCK_MS_CONFIG));
        assertEquals(0, config.get(ProducerConfig.LINGER_MS_CONFIG));
        assertEquals("all", config.get(ProducerConfig.ACKS_CONFIG));
        assertEquals(Boolean.TRUE, config.get(ProducerConfig.ENABLE_IDEMPOTENCE_CONFIG));
    }
}
