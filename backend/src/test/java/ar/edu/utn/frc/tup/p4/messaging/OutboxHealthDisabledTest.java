package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxHealthIndicator;
import jakarta.servlet.Filter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Apagar el indicador con management.health.outbox.enabled=false no deja al
 * servicio sin arrancar. El grupo messaging sigue incluyendo outbox, y sin el
 * control de membresia atado al mismo flag Actuator frenaria el arranque con
 * NoSuchHealthContributorException.
 *
 * <p>El application.properties de test tapa al de main, asi que el test repite
 * las lineas del grupo y comprueba que sean las mismas que las de main.</p>
 */
@SpringBootTest(properties = {
        OutboxHealthDisabledTest.GROUP_INCLUDE,
        OutboxHealthDisabledTest.GROUP_DETAILS,
        OutboxHealthDisabledTest.VALIDATE_MEMBERSHIP,
        "management.health.outbox.enabled=false"
})
class OutboxHealthDisabledTest {

    static final String GROUP_INCLUDE = "management.endpoint.health.group.messaging.include=outbox";
    static final String GROUP_DETAILS = "management.endpoint.health.group.messaging.show-details=always";
    static final String VALIDATE_MEMBERSHIP = "management.endpoint.health.validate-group-membership="
            + "${management.health.outbox.enabled:${management.health.defaults.enabled:true}}";

    private static final Path MAIN_PROPERTIES = Path.of("src", "main", "resources", "application.properties");

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private HealthEndpoint healthEndpoint;

    @Test
    @DisplayName("Con el indicador apagado el servicio arranca, sin el outbox y con el agregado UP")
    void disabledIndicatorStillStarts() throws Exception {
        assertEquals(0, context.getBeanNamesForType(OutboxHealthIndicator.class).length);
        assertEquals(Status.UP, healthEndpoint.health().getStatus());

        MockMvc mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        mvc.perform(get("/api/accounting/public/ping"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("Las lineas del grupo de este test son las de application.properties de main")
    void groupLinesMatchMain() throws IOException {
        List<String> main = Files.readAllLines(MAIN_PROPERTIES, StandardCharsets.UTF_8);

        for (String line : List.of(GROUP_INCLUDE, GROUP_DETAILS, VALIDATE_MEMBERSHIP)) {
            assertTrue(main.contains(line), "src/main application.properties should contain: " + line);
        }
    }
}
