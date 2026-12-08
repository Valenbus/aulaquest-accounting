package ar.edu.utn.frc.tup.p4.lives;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the lives availability route is on in every profile, unlike the other
 * read routes. It is the Gate of Roadmap: with the per-profile opt-in the other queries
 * use, it would not exist in the platform, which runs the production profile over this
 * base file, and the Gate would keep getting 404 (what happened to equip-summary until
 * PR #202). It depends on no profile-specific bean: no Courses, no identity provider.
 */
class LivesAvailabilityConfigTest {

    /** The main properties: the ones under src/test shadow them on the classpath. */
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");

    /** The flag that loads LivesAvailabilityController and its service. */
    private static final String FLAG = "app.lives.availability.enabled";

    @Test
    @DisplayName("el perfil base la prende, asi la hereda la plataforma")
    void theBaseProfileTurnsItOn() throws IOException {
        assertThat(mainProperties("application.properties").getProperty(FLAG))
                .as("el Gate de Roadmap la consume por el Gateway con el perfil prod")
                .isEqualTo("true");
    }

    @Test
    @DisplayName("ni prod ni dev la apagan")
    void neitherProductionNorDevTurnsItOff() throws IOException {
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
