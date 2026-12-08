package ar.edu.utn.frc.tup.p4.inventory;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the inventory read routes are opt-in by profile: production and dev
 * expose them and the base profile leaves them off. The production one is what Roadmap
 * and Mercado consume through the Gateway (equip-summary).
 */
class InventoryQueriesProductionConfigTest {

    /** The main properties: the ones under src/test shadow them on the classpath. */
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");

    /** The flag that loads InventoryQueryController and its service. */
    private static final String FLAG = "app.inventory.queries.enabled";

    @Test
    @DisplayName("prod expone las consultas de inventario")
    void productionEnablesInventoryQueries() throws IOException {
        assertThat(mainProperties("application-prod.properties").getProperty(FLAG))
                .as("equip-summary es el contrato HTTP de Roadmap y Mercado")
                .isEqualTo("true");
    }

    @Test
    @DisplayName("el perfil base las deja apagadas y dev las prende")
    void theBaseProfileLeavesThemOffAndDevTurnsThemOn() throws IOException {
        assertThat(mainProperties("application.properties").getProperty(FLAG))
                .as("opt-in por perfil, igual que app.accounts.queries-enabled")
                .isEqualTo("false");
        assertThat(mainProperties("application-dev.properties").getProperty(FLAG)).isEqualTo("true");
    }

    private static Properties mainProperties(String file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(MAIN_RESOURCES.resolve(file))) {
            properties.load(reader);
        }
        return properties;
    }
}
