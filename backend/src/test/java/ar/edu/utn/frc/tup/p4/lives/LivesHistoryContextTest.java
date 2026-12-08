package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.controllers.lives.LivesHistoryController;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesHistoryServiceImpl;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G12-HU82: cuando se carga el historial de vidas. Necesita su flag y el de las
 * consultas de cuenta, que trae la identidad; con uno solo, la aplicacion arranca
 * igual y el historial no existe.
 */
@SpringBootTest
class LivesHistoryContextTest {

    /** Los properties de main: los de test los tapan en el classpath, asi que se leen del disco. */
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("Sin el flag del historial arranca sin historial de vidas")
    void withoutTheFlagThereIsNoHistory() {
        // El application.properties de test no declara el flag: esto prueba la propiedad ausente.
        assertNoHistory(context);
    }

    @Test
    @DisplayName("main lo declara en false y dev no lo prende")
    void mainDeclaresTheFlagOffAndDevKeepsItOff() throws IOException {
        assertEquals("false", mainProperties("application.properties").getProperty("app.lives.history.enabled"),
                "declarado en false en la configuracion base");
        assertNull(mainProperties("application-dev.properties").getProperty("app.lives.history.enabled"),
                "dev no lo prende: hereda el false de la base");
    }

    @Test
    @DisplayName("prod prende el historial junto con las consultas de cuenta, que son las que lo cargan")
    void productionTurnsTheHistoryOnTogetherWithTheAccountQueries() throws IOException {
        Properties production = mainProperties("application-prod.properties");

        assertEquals("true", production.getProperty("app.lives.history.enabled"), "G12-HU82 T02");
        assertEquals("true", production.getProperty("app.accounts.queries-enabled"),
                "sin las consultas de cuenta el historial no se carga aunque su flag este prendido");
    }

    private static Properties mainProperties(String file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(MAIN_RESOURCES.resolve(file))) {
            properties.load(reader);
        }
        return properties;
    }

    @Nested
    @TestPropertySource(properties = {"app.lives.history.enabled=true", "app.accounts.queries-enabled=true"})
    class BothFlagsOn {

        @Autowired
        private ApplicationContext context;
        /** El adaptador real se simula porque el historial no consulta Cursos. */
        @MockitoBean
        private CourseAuthorizationPort courses;

        @Test
        @DisplayName("Con el historial y las consultas de cuenta prendidos se cargan el controller y el servicio")
        void historyIsLoaded() {
            assertEquals(1, context.getBeansOfType(LivesHistoryController.class).size());
            assertEquals(1, context.getBeansOfType(LivesHistoryServiceImpl.class).size());
        }
    }

    @Nested
    @TestPropertySource(properties = "app.lives.history.enabled=true")
    class HistoryFlagOnly {

        @Autowired
        private ApplicationContext context;

        @Test
        @DisplayName("Prendido sin las consultas de cuenta, arranca igual y el historial queda apagado")
        void historyStaysOffWithoutAccountQueries() {
            assertNoHistory(context);
        }
    }

    private static void assertNoHistory(ApplicationContext context) {
        assertTrue(context.getBeansOfType(LivesHistoryController.class).isEmpty(), "sin controller");
        assertTrue(context.getBeansOfType(LivesHistoryServiceImpl.class).isEmpty(), "sin servicio");
    }
}
