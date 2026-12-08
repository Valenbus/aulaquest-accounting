package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.KafkaTopicCheck;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.core.KafkaAdmin;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

/** Con el broker caido, el chequeo avisa y sigue: no frena al scheduler. */
class KafkaTopicCheckUnreachableBrokerTest {

    private KafkaTopicCheck checkAgainstUnreachableBroker() {
        MessagingProperties properties = new MessagingProperties();
        properties.setPublishTimeoutSeconds(1);
        KafkaAdmin admin = new KafkaAdmin(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, "localhost:1"));
        return new KafkaTopicCheck(admin, properties);
    }

    @Test
    @DisplayName("Sin broker, la consulta falla por timeout en vez de colgarse")
    void queryTimesOutWhenTheBrokerIsDown() {
        KafkaTopicCheck check = checkAgainstUnreachableBroker();

        assertTimeoutPreemptively(Duration.ofSeconds(15), () ->
                assertThrows(TimeoutException.class, () -> check.missingTopics(List.of("accounting.x.events"))));
    }

    @Test
    @DisplayName("Sin broker, el chequeo programado solo avisa: no lanza ni bloquea")
    void scheduledCheckOnlyWarnsWhenTheBrokerIsDown() {
        KafkaTopicCheck check = checkAgainstUnreachableBroker();

        assertTimeoutPreemptively(Duration.ofSeconds(15), () -> assertDoesNotThrow(check::checkAccountingTopics));
    }
}
