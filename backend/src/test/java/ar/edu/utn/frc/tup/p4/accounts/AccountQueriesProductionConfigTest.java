package ar.edu.utn.frc.tup.p4.accounts;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Verifies that the production profile exposes the account queries authorized through Courses. */
class AccountQueriesProductionConfigTest {
    private static final Path PRODUCTION_PROPERTIES = Path.of(
            "src", "main", "resources", "application-prod.properties");

    @Test
    void productionEnablesAccountQueries() throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(PRODUCTION_PROPERTIES)) {
            properties.load(reader);
        }

        assertThat(properties.getProperty("app.accounts.queries-enabled")).isEqualTo("true");
    }
}
