package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantProperties;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertiesPropertySource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Verifies that the production profile turns on the manual coin grant, that the base profile
 * keeps it off for dev and tests, and the default limit of students per grant.
 */
class CoinGrantProductionConfigTest {
    private static final Path PRODUCTION_PROPERTIES = Path.of(
            "src", "main", "resources", "application-prod.properties");
    private static final Path BASE_PROPERTIES = Path.of(
            "src", "main", "resources", "application.properties");
    private static final Path DEPLOY_COMPOSE = Path.of(".tpi", "platform", "docker-compose.yml");
    private static final String GRANT_FLAG = "app.coins.grant.enabled";
    private static final String MAX_STUDENTS = "app.coins.grant.max-students";

    /** On by default, and COIN_GRANT_ENABLED=false still turns it off without a build. */
    @Test
    void productionEnablesTheCoinGrant() throws IOException {
        assertThat(load(PRODUCTION_PROPERTIES).getProperty(GRANT_FLAG)).isEqualTo("${COIN_GRANT_ENABLED:true}");
    }

    @Test
    void productionKeepsWhatTheCoinGrantNeeds() throws IOException {
        Properties production = load(PRODUCTION_PROPERTIES);
        Properties base = load(BASE_PROPERTIES);

        assertThat(production.getProperty("app.accounts.queries-enabled")).isEqualTo("true");
        assertThat(production.getProperty("app.coins.writer.enabled",
                base.getProperty("app.coins.writer.enabled"))).isEqualTo("true");
        assertThat(production.getProperty("app.holds.commands.enabled",
                base.getProperty("app.holds.commands.enabled"))).isEqualTo("true");
    }

    /**
     * Fixed false, never read from COIN_GRANT_ENABLED: the deploy compose always passes it (true by
     * default), and a dev run without account queries would not start.
     */
    @Test
    void baseProfileKeepsTheCoinGrantOff() throws IOException {
        assertThat(load(BASE_PROPERTIES).getProperty(GRANT_FLAG)).isEqualTo("false");
    }

    /**
     * 200 by default (#543): a grant locks every recipient until its commit, and about 600 of them
     * already make a concurrent hold wait past the 5 s lock timeout. Prod does not override it.
     */
    @Test
    void everyProfileLimitsTheStudentsOfAGrant() throws IOException {
        assertThat(load(BASE_PROPERTIES).getProperty(MAX_STUDENTS)).isEqualTo("${COIN_GRANT_MAX_STUDENTS:200}");
        assertThat(load(PRODUCTION_PROPERTIES).getProperty(MAX_STUDENTS)).isNull();
    }

    /** Without the line in the compose, setting the variable in .env never reaches the container. */
    @Test
    void deployComposePassesTheLimitOfStudents() throws IOException {
        assertThat(Files.readString(DEPLOY_COMPOSE))
                .contains("COIN_GRANT_MAX_STUDENTS: ${COIN_GRANT_MAX_STUDENTS-200}");
    }

    /** What the application binds, not only the text: 200 pass, 201 get TOO_MANY_STUDENTS. */
    @Test
    void theBaseFileBindsALimitOfTwoHundred() throws IOException {
        assertThat(bindBase(Map.of()).maxStudents()).isEqualTo(200);
    }

    /** COIN_GRANT_MAX_STUDENTS= in .env reaches the app empty (the compose uses "-"): no limit. */
    @Test
    void anEmptyVariableRemovesTheLimit() throws IOException {
        assertThat(bindBase(Map.of("COIN_GRANT_MAX_STUDENTS", "")).maxStudents()).isNull();
    }

    private static CoinGrantProperties bindBase(Map<String, Object> variables) throws IOException {
        MutablePropertySources sources = new MutablePropertySources();
        sources.addFirst(new MapPropertySource("variables", variables));
        sources.addLast(new PropertiesPropertySource("base", load(BASE_PROPERTIES)));
        Binder binder = new Binder(ConfigurationPropertySources.from(sources),
                new PropertySourcesPlaceholdersResolver(sources));
        return binder.bind("app.coins.grant", CoinGrantProperties.class).get();
    }

    private static Properties load(Path file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(file)) {
            properties.load(reader);
        }
        return properties;
    }
}
