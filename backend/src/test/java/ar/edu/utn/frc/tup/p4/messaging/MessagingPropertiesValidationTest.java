package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * Un valor que dejaria al relay o a los listeners funcionando mal en
 * silencio tiene que impedir el arranque.
 */
class MessagingPropertiesValidationTest {

    /** Registra solo las propiedades de mensajeria, sin el resto del servicio. */
    @Configuration
    @EnableConfigurationProperties(MessagingProperties.class)
    static class PropertiesOnly {
    }

    private final ApplicationContextRunner runner =
            new ApplicationContextRunner().withUserConfiguration(PropertiesOnly.class);

    @ParameterizedTest
    @ValueSource(strings = {
        "accounting.messaging.retry-max-attempts=0",
        "accounting.messaging.dependency-retry-initial-millis=0",
        "accounting.messaging.dependency-retry-multiplier=0.5",
        "accounting.messaging.dependency-retry-max-interval-millis=0",
        "accounting.messaging.dependency-retry-max-interval-millis=120001",
        "accounting.messaging.dependency-retry-max-elapsed-millis=0",
        "accounting.messaging.relay-batch-size=0",
        "accounting.messaging.cleanup-batch-size=0",
        "accounting.messaging.publish-timeout-seconds=0",
        "accounting.messaging.outbox-health-max-pending-age=500ms",
        "accounting.messaging.outbox-health-max-pending-age=0s",
        "accounting.messaging.outbox-health-max-pending-age=-5m",
        "accounting.messaging.outbox-health-max-pending-age=cinco-minutos"
    })
    @DisplayName("Un valor fuera de rango frena el arranque en vez de fallar callado")
    void outOfRangeValuesFailAtStartup(String property) {
        runner.withPropertyValues(property)
                .run(context -> assertNotNull(context.getStartupFailure(), property + " tendria que fallar"));
    }

    @Test
    @DisplayName("Los valores por defecto son validos")
    void defaultsAreValid() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            assertEquals(3L, context.getBean(MessagingProperties.class).getRetryMaxAttempts());
            assertEquals(60_000L,
                    context.getBean(MessagingProperties.class).getDependencyRetryMaxElapsedMillis());
        });
    }
}
