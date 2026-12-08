package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.listeners.coinholds.CollectiveChargeInboundHandler;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The collective charge ships turned on, and so do the hold commands it is built on.
 *
 * <p>With the flag off Market's batch is ignored without a reply, and the goal waits forever
 * (#309). With the flag on and the hold commands off the application fails at startup.</p>
 *
 * <p>The test properties shadow the main ones, so the real default is read from the main file.</p>
 */
class CollectiveChargeDefaultFlagTest {

    @Test
    @DisplayName("El cobro en lote viaja prendido: apagado, la meta de Mercado espera para siempre")
    void theCollectiveChargeIsOnByDefault() throws IOException {
        Properties main = mainProperties();

        assertThat(main.getProperty("app.holds.collective.enabled"))
                .as("off, Market's batch is ignored without a reply")
                .isEqualTo("true");
        assertThat(main.getProperty("app.holds.commands.enabled"))
                .as("the batch is built on the hold service: without it the app does not start")
                .isEqualTo("true");
    }

    @Test
    @DisplayName("El tope del lote esta puesto: un lote sin tope bloquea cuentas sin limite")
    void theBatchSizeLimitIsSet() throws IOException {
        assertThat(mainProperties().getProperty("app.holds.collective.max-batch-size"))
                .as("one command locks one account per contribution")
                .isNotBlank();
    }

    @Test
    @DisplayName("El handler esta detras del flag, no suelto en el contexto")
    void theHandlerIsBehindTheFlag() {
        ConditionalOnProperty flag = CollectiveChargeInboundHandler.class
                .getAnnotation(ConditionalOnProperty.class);

        assertThat(flag).as("without the annotation the handler would consume with the flag off").isNotNull();
        assertThat(flag.name()).containsExactly("app.holds.collective.enabled");
        assertThat(flag.havingValue()).isEqualTo("true");
    }

    private static Properties mainProperties() throws IOException {
        Properties main = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources/application.properties"))) {
            main.load(in);
        }
        return main;
    }
}
