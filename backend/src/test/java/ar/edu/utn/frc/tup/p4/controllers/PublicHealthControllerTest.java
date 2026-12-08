package ar.edu.utn.frc.tup.p4.controllers;

import jakarta.servlet.Filter;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * El health check publico, con el HealthEndpoint real de Actuator: sin
 * identidad del gateway responde, y solo con el estado agregado. Una ruta
 * privada sigue pidiendo identidad.
 */
// Sin el cache del ping (API-02, PublicHealthControllerCacheTest): cada llamada ve el estado del momento.
@SpringBootTest(properties = "app.api.public-ping-cache-ttl=0s")
class PublicHealthControllerTest {

    private static final String PING = "/api/accounting/public/ping";

    /** Indicador de prueba que se puede tirar abajo, como si fallara la base. */
    @TestConfiguration
    static class SwitchableHealth {

        /** true mientras el indicador reporta UP. */
        private final AtomicBoolean up = new AtomicBoolean(true);

        @Bean
        AtomicBoolean healthSwitch() {
            return up;
        }

        @Bean
        HealthIndicator switchableHealthIndicator() {
            return () -> up.get() ? Health.up().build() : Health.down().build();
        }
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private AtomicBoolean healthSwitch;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        healthSwitch.set(true);
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    @DisplayName("Sin headers del gateway, el ping publico responde 200 con status UP y nada mas")
    void publicPingNeedsNoIdentity() throws Exception {
        mvc.perform(get(PING))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    @DisplayName("Si un componente cae, el ping responde 503 con el estado real")
    void unhealthyServiceAnswers503() throws Exception {
        healthSwitch.set(false);

        mvc.perform(get(PING))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.status").value("DOWN"));
    }

    @Test
    @DisplayName("Fuera del prefijo publico, sin identidad sigue siendo 401")
    void privateRoutesStillRequireIdentity() throws Exception {
        mvc.perform(get("/api/accounting/courses/c-1/accounts/me"))
                .andExpect(status().isUnauthorized());
    }
}
