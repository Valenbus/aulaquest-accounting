package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogReading;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxBacklogState;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxHealthIndicator;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import jakarta.servlet.Filter;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.StatusAggregator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.cloud.netflix.eureka.EurekaHealthCheckHandler;
import org.springframework.context.annotation.Bean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Un outbox DELAYED no saca al servicio de la plataforma: con el contexto
 * real de Actuator, el agregado sigue UP, el ping publico responde 200 y el
 * handler de Eureka (healthcheck.enabled) informa la instancia UP. Si alguien
 * agrega DELAYED a management.endpoint.health.status.order antes de UP, o
 * cambia el indicador a DOWN, este test falla. Agregado despues de UP no cambia
 * el agregado: el SimpleStatusAggregator se queda con el de menor indice.
 *
 * <p>Un indicador DOWN de verdad si baja todo: es el control de que el
 * handler de Eureka mira los indicadores y no responde UP siempre.</p>
 */
@SpringBootTest(properties = {
        "management.endpoint.health.group.messaging.include=outbox",
        "management.endpoint.health.group.messaging.show-details=always",
        // Sin el cache del ping (API-02): cada prueba cambia el estado y lo lee enseguida.
        "app.api.public-ping-cache-ttl=0s"
})
class OutboxHealthAggregationTest {

    private static final String PING = "/api/accounting/public/ping";

    /** Indicador de control que se puede tirar abajo, como si fallara la base. */
    @TestConfiguration
    static class SwitchableHealth {

        /** true mientras el indicador de control reporta UP. */
        private final AtomicBoolean up = new AtomicBoolean(true);

        @Bean
        AtomicBoolean outboxAggregationSwitch() {
            return up;
        }

        @Bean
        HealthIndicator controlHealthIndicator() {
            return () -> up.get() ? Health.up().build() : Health.down().build();
        }
    }

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private OutboxBacklogState state;

    @Autowired
    private HealthEndpoint healthEndpoint;

    @Autowired
    private StatusAggregator statusAggregator;

    @Autowired
    private AtomicBoolean outboxAggregationSwitch;

    private MockMvc mvc;

    private EurekaHealthCheckHandler eureka;

    @BeforeEach
    void setUp() {
        outboxAggregationSwitch.set(true);
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        eureka = new EurekaHealthCheckHandler(statusAggregator);
        eureka.setApplicationContext(context);
        eureka.afterPropertiesSet();
        eureka.start();
    }

    @AfterEach
    void tearDown() {
        eureka.stop();
        state.record(new OutboxBacklogReading(0, 0, Instant.now()));
    }

    private void delayOutbox() {
        state.record(new OutboxBacklogReading(25, 3_600, Instant.now()));
    }

    @Test
    @DisplayName("El outbox DELAYED se ve en su componente, pero el agregado de Actuator sigue UP")
    void delayedOutboxKeepsTheAggregateUp() {
        delayOutbox();

        assertEquals(OutboxHealthIndicator.DELAYED, healthEndpoint.healthForPath("outbox").getStatus());
        assertEquals(Status.UP, healthEndpoint.health().getStatus());
    }

    @Test
    @DisplayName("Con el outbox DELAYED, Eureka sigue viendo la instancia UP")
    void delayedOutboxKeepsTheEurekaInstanceUp() {
        delayOutbox();

        assertEquals(InstanceStatus.UP, eureka.getStatus(InstanceStatus.UNKNOWN));
    }

    @Test
    @DisplayName("Con el outbox DELAYED, el ping publico responde 200 UP")
    void delayedOutboxKeepsThePublicPingUp() throws Exception {
        delayOutbox();

        mvc.perform(get(PING))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    @DisplayName("El grupo messaging muestra el estado DELAYED con sus contadores")
    void messagingGroupShowsTheDetails() throws Exception {
        delayOutbox();

        mvc.perform(get("/actuator/health/messaging"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.outbox.status").value("DELAYED"))
                .andExpect(jsonPath("$.components.outbox.details.pending").value(25))
                .andExpect(jsonPath("$.components.outbox.details.oldest_pending_age_seconds").value(3_600));
    }

    @Test
    @DisplayName("El health general no muestra los detalles del outbox")
    void rootHealthHidesTheDetails() throws Exception {
        delayOutbox();

        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    @DisplayName("Control: un indicador DOWN de verdad si baja la instancia en Eureka y el ping")
    void aRealDownStillTakesTheInstanceDown() throws Exception {
        delayOutbox();
        outboxAggregationSwitch.set(false);

        assertEquals(InstanceStatus.DOWN, eureka.getStatus(InstanceStatus.UNKNOWN));
        mvc.perform(get(PING)).andExpect(status().isServiceUnavailable());
    }
}
