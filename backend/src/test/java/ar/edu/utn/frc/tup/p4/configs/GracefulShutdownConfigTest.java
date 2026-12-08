package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Apagado ordenado (plan de resiliencia, 6.9): un redeploy no corta pedidos HTTP a la mitad
 * ni abandona una vuelta del relay. Vive en application.properties, asi que vale para todos
 * los perfiles; ningun perfil lo pisa.
 */
class GracefulShutdownConfigTest {

    private static final Duration ORCHESTRATOR_GRACE = Duration.ofSeconds(30);

    @Test
    void theServiceShutsDownGracefully() throws IOException {
        Properties base = load("application.properties");

        assertEquals("graceful", base.getProperty("server.shutdown"));
        assertEquals("true", base.getProperty("spring.task.scheduling.shutdown.await-termination"));
    }

    @Test
    void theWaitEndsBeforeTheOrchestratorKillsTheProcess() throws IOException {
        Properties base = load("application.properties");

        Duration phase = Duration.parse("PT" + base.getProperty("spring.lifecycle.timeout-per-shutdown-phase"));
        Duration scheduler = Duration.parse("PT"
                + base.getProperty("spring.task.scheduling.shutdown.await-termination-period"));

        assertTrue(phase.compareTo(ORCHESTRATOR_GRACE) < 0, "shutdown phase: " + phase);
        assertTrue(scheduler.compareTo(ORCHESTRATOR_GRACE) < 0, "scheduler wait: " + scheduler);
    }

    @Test
    void noProfileOverridesTheShutdown() throws IOException {
        for (String profile : new String[] {"application-dev.properties", "application-prod.properties"}) {
            Properties properties = load(profile);

            assertNull(properties.getProperty("server.shutdown"), profile);
            assertNull(properties.getProperty("spring.lifecycle.timeout-per-shutdown-phase"), profile);
        }
    }

    /** Lee el archivo de main: en el classpath de test, application.properties es el de test. */
    private static Properties load(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources", name))) {
            properties.load(in);
        }
        return properties;
    }
}
