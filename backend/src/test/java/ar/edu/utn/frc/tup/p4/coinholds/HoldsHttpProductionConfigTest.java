package ar.edu.utn.frc.tup.p4.coinholds;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the production profile turns on the synchronous direct-purchase holds (#499, #500),
 * that it keeps the hold commands they need, and that the deploy compose passes the variable that
 * turns them off.
 */
class HoldsHttpProductionConfigTest {
    private static final Path PRODUCTION_PROPERTIES = Path.of(
            "src", "main", "resources", "application-prod.properties");
    private static final Path BASE_PROPERTIES = Path.of(
            "src", "main", "resources", "application.properties");
    private static final Path DEPLOY_COMPOSE = Path.of(".tpi", "platform", "docker-compose.yml");
    private static final String HTTP_FLAG = "app.holds.http.enabled";

    /** On by default, and APP_HOLDS_HTTP_ENABLED=false still turns it off without a build. */
    @Test
    void productionEnablesTheHttpHolds() throws IOException {
        assertThat(load(PRODUCTION_PROPERTIES).getProperty(HTTP_FLAG)).isEqualTo("${APP_HOLDS_HTTP_ENABLED:true}");
    }

    /** Without the hold commands the HTTP path does not start (CoinHoldSyncServiceImpl). */
    @Test
    void productionKeepsTheHoldCommands() throws IOException {
        Properties production = load(PRODUCTION_PROPERTIES);
        Properties base = load(BASE_PROPERTIES);

        assertThat(production.getProperty("app.holds.commands.enabled",
                base.getProperty("app.holds.commands.enabled"))).isEqualTo("true");
    }

    @Test
    void baseProfileKeepsTheHttpHoldsOff() throws IOException {
        assertThat(load(BASE_PROPERTIES).getProperty(HTTP_FLAG)).isEqualTo("${APP_HOLDS_HTTP_ENABLED:false}");
    }

    /** Without the line in the compose, setting the variable in .env never reaches the container. */
    @Test
    void deployComposePassesTheVariable() throws IOException {
        assertThat(Files.readString(DEPLOY_COMPOSE))
                .contains("APP_HOLDS_HTTP_ENABLED: ${APP_HOLDS_HTTP_ENABLED:-true}");
    }

    private static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        return properties;
    }
}
