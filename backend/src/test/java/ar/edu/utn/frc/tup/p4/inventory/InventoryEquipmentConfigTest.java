package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryEquipmentController;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryEquipmentServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The equipment selection is on in every profile, unlike the inventory read routes:
 * with the per-profile opt-in those use, the route would not exist in the platform,
 * which runs the production profile over the base file, and a bought item could never
 * enter a challenge (the reservation only takes EQUIPPED items).
 * <p>Because it is on everywhere, its bean graph may not depend on a flag that is not.
 * {@link InventoryIdentityPort} is also what the read routes use, and this test starts
 * the context with exactly the three values the base profile gives: the equipment and
 * writer flags on and the queries flag off. Matias' review of PR #209 found the context
 * broken that way, and tests with a mocked use case never build that graph.
 */
@SpringBootTest
@TestPropertySource(properties = {
        "app.inventory.equipment.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.inventory.queries.enabled=false"
})
class InventoryEquipmentConfigTest {

    /** The main properties: the ones under src/test shadow them on the classpath. */
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");

    /** The flag that loads InventoryEquipmentController and its service. */
    private static final String FLAG = "app.inventory.equipment.enabled";

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("la ruta arranca con las consultas de inventario apagadas")
    void theRouteStartsWithTheInventoryQueriesOff() {
        assertThat(context.getBeansOfType(InventoryEquipmentController.class)).isNotEmpty();
        assertThat(context.getBeansOfType(InventoryEquipmentServiceImpl.class)).isNotEmpty();
        assertThat(context.getBeansOfType(InventoryIdentityPort.class))
                .as("el caso de uso lo inyecta, y el flag de las consultas esta en false")
                .isNotEmpty();
    }

    @Test
    @DisplayName("el perfil base deja justo esa combinacion de flags")
    void theBaseProfileLeavesThatVeryCombinationOfFlags() throws IOException {
        Properties base = mainProperties("application.properties");
        assertThat(base.getProperty(FLAG))
                .as("sin equipar, un item comprado nunca entra a un desafio")
                .isEqualTo("true");
        assertThat(base.getProperty("app.inventory.writer.enabled")).isEqualTo("true");
        assertThat(base.getProperty("app.inventory.queries.enabled")).isEqualTo("false");
        assertThat(mainProperties("application-prod.properties").getProperty(FLAG)).isNull();
        assertThat(mainProperties("application-dev.properties").getProperty(FLAG)).isNull();
    }

    private static Properties mainProperties(String file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(MAIN_RESOURCES.resolve(file))) {
            properties.load(reader);
        }
        return properties;
    }
}
