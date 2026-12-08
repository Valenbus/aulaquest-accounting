package ar.edu.utn.frc.tup.p4.configs;

import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.util.PropertyPlaceholderHelper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Verifies that the production profile never falls back to a local address (issue #252).
 *
 * <p>The base profile keeps local defaults so dev and the tests start with no variables. In
 * production those defaults are the dangerous case: a deployment missing a variable would come
 * up pointing at an Eureka or a Kafka that do not exist and stay alive but isolated, instead of
 * failing. Production therefore declares them with no default, like the datasource already
 * does.</p>
 */
class ProductionEnvironmentConfigTest {

    /** The main properties: the ones under src/test shadow them on the classpath. */
    private static final Path MAIN_RESOURCES = Path.of("src", "main", "resources");

    /** Resolves ${VAR:default} like Spring does, failing on an unresolvable placeholder. */
    private static final PropertyPlaceholderHelper PLACEHOLDERS =
            new PropertyPlaceholderHelper("${", "}", ":", null, false);

    /** The only local address prod may keep: see productionNeverPointsAtLocalhost. */
    private static final String SWAGGER_URL = "app.url";

    /** Properties that must come from the environment, with no local fallback. */
    private static final String[] MANDATORY_IN_PRODUCTION = {
        "eureka.client.service-url.defaultZone",
        "spring.kafka.bootstrap-servers",
        "spring.datasource.url",
        "spring.datasource.username",
        "spring.datasource.password",
    };

    @Test
    @DisplayName("prod no deja ningun valor por defecto: sin la variable, el arranque corta")
    void productionLeavesNoDefaultForTheAddressesItNeeds() throws IOException {
        Properties production = mainProperties("application-prod.properties");
        Properties noVariables = new Properties();
        for (String key : MANDATORY_IN_PRODUCTION) {
            String value = production.getProperty(key);
            assertThat(value).as("%s tiene que estar declarada en prod", key).isNotNull();
            // Resolverla sin ninguna variable tiene que fallar: un ${VAR:default}, aunque este
            // anidado, arrancaria igual apuntando a otro lado.
            assertThatThrownBy(() -> PLACEHOLDERS.replacePlaceholders(value, noVariables))
                    .as("%s no puede resolverse sin una variable de entorno", key)
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test
    @DisplayName("prod acepta las dos variables del broker, como el perfil base")
    void productionAcceptsBothBrokerVariables() throws IOException {
        String value = mainProperties("application-prod.properties").getProperty("spring.kafka.bootstrap-servers");
        Properties compose = new Properties();
        compose.setProperty("KAFKA_SERVERS", "event-bus:29092");
        Properties notifications = new Properties();
        notifications.setProperty("KAFKA_BOOTSTRAP_SERVERS", "broker:9092");

        assertThat(PLACEHOLDERS.replacePlaceholders(value, compose))
                .as("la que inyecta tpi-system-compose")
                .isEqualTo("event-bus:29092");
        assertThat(PLACEHOLDERS.replacePlaceholders(value, notifications))
                .as("la que documenta T11 (persona-8-handoff.md)")
                .isEqualTo("broker:9092");
    }

    @Test
    @DisplayName("prod no apunta a localhost por ningun lado")
    void productionNeverPointsAtLocalhost() throws IOException {
        Properties production = mainProperties("application-prod.properties");
        for (String key : production.stringPropertyNames()) {
            // app.url es la excepcion documentada: la lee solo SpringDocConfig, que es una
            // @Configuration sin condicion, y Swagger esta apagado en prod. Exigir la variable
            // haria fallar el arranque por un valor que nadie publica.
            if (!SWAGGER_URL.equals(key)) {
                assertThat(production.getProperty(key))
                        .as("%s apunta a una direccion local en produccion", key)
                        .doesNotContain("localhost")
                        .doesNotContain("127.0.0.1");
            }
        }
    }

    @Test
    @DisplayName("prod no hereda un localhost del perfil base")
    void productionInheritsNoLocalhostFromTheBaseProfile() throws IOException {
        Properties base = mainProperties("application.properties");
        Properties production = mainProperties("application-prod.properties");
        for (String key : base.stringPropertyNames()) {
            boolean local = base.getProperty(key).contains("localhost") || base.getProperty(key).contains("127.0.0.1");
            if (local && !SWAGGER_URL.equals(key)) {
                assertThat(production.getProperty(key))
                        .as("%s cae a una direccion local del perfil base: prod tiene que pisarla", key)
                        .isNotNull();
            }
        }
    }

    @Test
    @DisplayName("prod recibe los eventos de la plataforma salvo que se apaguen; el base los deja apagados")
    void productionConsumesPlatformEvents() throws IOException {
        String flag = "accounting.messaging.consumers-enabled";
        String value = mainProperties("application-prod.properties").getProperty(flag);
        assertThat(PLACEHOLDERS.replacePlaceholders(value, new Properties()))
                .as("sin la variable, Accounting tiene que recibir lo de Cursos, Motor, Mercado y Backoffice")
                .isEqualTo("true");
        Properties emergency = new Properties();
        emergency.setProperty("KAFKA_CONSUMERS_ENABLED", "false");
        assertThat(PLACEHOLDERS.replacePlaceholders(value, emergency))
                .as("KAFKA_CONSUMERS_ENABLED=false es el apagado de emergencia del runbook")
                .isEqualTo("false");
        assertThat(mainProperties("application.properties").getProperty(flag))
                .as("el perfil base los deja apagados para que los tests no consuman")
                .isEqualTo("${KAFKA_CONSUMERS_ENABLED:false}");
    }

    @Test
    @DisplayName("el perfil base no elige un perfil: lo fija siempre quien despliega")
    void baseProfileChoosesNoProfile() throws IOException {
        Properties base = mainProperties("application.properties");
        // A deployment that forgot SPRING_PROFILES_ACTIVE would come up in dev without
        // warning, with Swagger on and the consumers off. With no profile it fails instead:
        // the datasource is declared only by each profile.
        assertThat(base.getProperty("spring.profiles.active"))
                .as("un perfil fijo en el archivo base arrancaria en dev a quien olvido la variable")
                .isNull();
        assertThat(base.getProperty("spring.profiles.default"))
                .as("un perfil por defecto tiene el mismo efecto que uno fijo")
                .isNull();
    }

    @Test
    @DisplayName("prod no carga datos de ejemplo")
    void productionLoadsNoSampleData() throws IOException {
        Properties production = mainProperties("application-prod.properties");
        assertThat(production.getProperty("spring.sql.init.mode"))
                .as("un seed en produccion escribiria datos que nadie pidio")
                .isNull();
        assertThat(production.getProperty("spring.jpa.hibernate.ddl-auto"))
                .as("el esquema lo maneja Flyway, nunca Hibernate")
                .isEqualTo("validate");
    }

    private static Properties mainProperties(String file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(MAIN_RESOURCES.resolve(file))) {
            properties.load(reader);
        }
        return properties;
    }
}
