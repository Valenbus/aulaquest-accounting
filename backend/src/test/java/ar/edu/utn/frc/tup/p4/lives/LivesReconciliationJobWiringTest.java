package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationJob;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesReconciliationService;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;

/**
 * G12-HU83 T01: cuando se crea el job de conciliacion de vidas. Necesita sus dos
 * flags, como el de monedas, y main los trae prendidos.
 */
class LivesReconciliationJobWiringTest {

    /** Los properties de main: los de test los tapan en el classpath, asi que se leen del disco. */
    private static final Path MAIN_PROPERTIES = Path.of("src", "main", "resources", "application.properties");

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withBean(LivesReconciliationService.class, () -> mock(LivesReconciliationService.class))
            .withBean(LivesReconciliationMetrics.class,
                    () -> new LivesReconciliationMetrics(new SimpleMeterRegistry()))
            .withPropertyValues("app.lives.reconciliation.batch-size=200")
            .withBean(LivesReconciliationJob.class);

    @Test
    @DisplayName("Con los dos flags prendidos se crea el job")
    void bothFlagsOn() {
        runner.withPropertyValues("app.lives.reconciliation.enabled=true", "app.lives.reconciliation.job-enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(LivesReconciliationJob.class).size()));
    }

    @Test
    @DisplayName("Sin el flag del job, o apagado, no se crea")
    void jobFlagOffOrMissing() {
        runner.withPropertyValues("app.lives.reconciliation.enabled=true")
                .run(context -> assertEquals(0, context.getBeansOfType(LivesReconciliationJob.class).size()));
        runner.withPropertyValues("app.lives.reconciliation.enabled=true",
                        "app.lives.reconciliation.job-enabled=false")
                .run(context -> assertEquals(0, context.getBeansOfType(LivesReconciliationJob.class).size()));
    }

    @Test
    @DisplayName("Sin el flag del servicio no se crea, aunque el del job este prendido")
    void serviceFlagOff() {
        runner.withPropertyValues("app.lives.reconciliation.job-enabled=true")
                .run(context -> assertEquals(0, context.getBeansOfType(LivesReconciliationJob.class).size()));
    }

    @Test
    @DisplayName("main trae prendidos el servicio y el job, igual que en monedas")
    void mainTurnsTheJobOn() throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(MAIN_PROPERTIES)) {
            properties.load(reader);
        }
        assertEquals("true", properties.getProperty("app.lives.reconciliation.enabled"));
        assertEquals("true", properties.getProperty("app.lives.reconciliation.job-enabled"));
    }
}
