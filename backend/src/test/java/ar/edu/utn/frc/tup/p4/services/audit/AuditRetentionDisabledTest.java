package ar.edu.utn.frc.tup.p4.services.audit;

import ar.edu.utn.frc.tup.p4.repositories.audit.ArchivedCohortReader;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditRetentionPurger;
import ar.edu.utn.frc.tup.p4.services.impl.audit.AuditRetentionJob;
import ar.edu.utn.frc.tup.p4.services.impl.audit.RetentionParametersClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;

import java.io.IOException;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Con app.audit.retention.enabled=false (el perfil base: necesita MySQL) no existe ninguna pieza
 * de la retencion: nada llama a Backoffice ni lee los archivados. Prod la prende.
 */
@SpringBootTest
class AuditRetentionDisabledTest {

    @Autowired
    private ApplicationContext context;

    @Test
    @DisplayName("Con el flag apagado no hay cliente de PAR-16, ni lector, ni calendario, ni borrado")
    void nothingExistsWhenDisabled() {
        assertThat(context.getBeansOfType(RetentionParametersClient.class)).isEmpty();
        assertThat(context.getBeansOfType(ArchivedCohortReader.class)).isEmpty();
        assertThat(context.getBeansOfType(AuditRetentionSchedule.class)).isEmpty();
        assertThat(context.getBeansOfType(AuditRetentionPurger.class)).isEmpty();
        assertThat(context.getBeansOfType(AuditRetentionJob.class)).isEmpty();
    }

    // El contexto de arriba lee src/test/resources/application.properties, que fija el flag en false:
    // esto controla el valor que se despliega, el del perfil base.
    @Test
    @DisplayName("El perfil base despliega la retencion apagada y prod la prende")
    void theBaseProfileShipsItDisabledAndProdEnablesIt() throws IOException {
        assertThat(mainProperties("application.properties").getProperty("app.audit.retention.enabled"))
                .isEqualTo("false");
        assertThat(mainProperties("application-prod.properties").getProperty("app.audit.retention.enabled"))
                .as("decision del 2026-10-23: borrado automatico, sin preaviso")
                .isEqualTo("true");
    }

    private static Properties mainProperties(String file) throws IOException {
        Properties properties = new Properties();
        try (Reader reader = Files.newBufferedReader(Path.of("src", "main", "resources", file),
                StandardCharsets.UTF_8)) {
            properties.load(reader);
        }
        return properties;
    }
}
