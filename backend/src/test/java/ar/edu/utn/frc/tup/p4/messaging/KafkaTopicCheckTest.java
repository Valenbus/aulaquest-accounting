package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.KafkaTopicCheck;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.errors.InvalidReplicationFactorException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * El chequeo de topicos contra un broker real.
 *
 * <p>Usa nombres unicos y no los de AccountingTopic: el broker de test crea
 * topicos solo, asi que los accounting.* existen o no segun que otros tests
 * hayan corrido antes.</p>
 */
class KafkaTopicCheckTest extends AbstractKafkaIntegrationTest {
    private static final long CREATE_TIMEOUT_MILLIS = 30_000;
    private static final long RETRY_PAUSE_MILLIS = 500;

    @Autowired
    private KafkaTopicCheck topicCheck;

    @Test
    @DisplayName("Devuelve solo los topicos que no existen en el broker, en el orden pedido")
    void reportsOnlyTheTopicsMissingFromTheBroker() throws Exception {
        String existing = "accounting.prueba-" + UUID.randomUUID() + ".events";
        String missing = "accounting.prueba-" + UUID.randomUUID() + ".events";
        createTopic(existing);

        assertEquals(List.of(missing), topicCheck.missingTopics(List.of(existing, missing)));
    }

    // Con la suite completa la maquina va cargada y el broker KRaft del contenedor puede
    // quedar un rato "fenced" (no llego a avisarle al controlador que sigue vivo): ahi
    // rechaza crear topicos con InvalidReplicationFactorException y se recupera solo a
    // los pocos segundos. Se reintenta solo ese caso; cualquier otra falla corta el test.
    private static void createTopic(String name) throws Exception {
        long deadline = System.currentTimeMillis() + CREATE_TIMEOUT_MILLIS;
        try (AdminClient admin = AdminClient.create(
                Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            while (true) {
                try {
                    admin.createTopics(List.of(new NewTopic(name, 1, (short) 1))).all()
                            .get(CREATE_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS);
                    return;
                } catch (ExecutionException exception) {
                    if (!(exception.getCause() instanceof InvalidReplicationFactorException)
                            || System.currentTimeMillis() >= deadline) {
                        throw exception;
                    }
                    Thread.sleep(RETRY_PAUSE_MILLIS);
                }
            }
        }
    }
}
