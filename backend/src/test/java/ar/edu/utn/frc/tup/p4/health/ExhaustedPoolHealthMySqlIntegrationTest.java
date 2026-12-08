package ar.edu.utn.frc.tup.p4.health;

import ar.edu.utn.frc.tup.p4.configs.DatabaseHealthIndicator;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.HikariPoolTimeout;
import com.netflix.appinfo.InstanceInfo.InstanceStatus;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.servlet.Filter;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.actuate.endpoint.HealthEndpoint;
import org.springframework.boot.health.actuate.endpoint.StatusAggregator;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.cloud.netflix.eureka.EurekaHealthCheckHandler;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Con el pool de los pedidos agotado contra el MySQL real, el servicio sigue en la
 * plataforma: el indicador db usa su propio pool (DatabaseHealthIndicator), asi que el
 * agregado de Actuator, el handler de Eureka y el ping publico siguen UP. Antes, el
 * indicador de Spring Boot pedia la conexion al mismo pool, daba DOWN y Eureka sacaba
 * la instancia (docs/observability/health.md).
 */
class ExhaustedPoolHealthMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String PING = "/api/accounting/public/ping";

    /** Hikari no acepta menos de 250 ms; con los 3 s de la aplicacion el test esperaria de mas. */
    private static final long POOL_WAIT_MILLIS = 250;

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private DataSource dataSource;

    @Autowired
    private HealthEndpoint healthEndpoint;

    @Autowired
    private StatusAggregator statusAggregator;

    @Autowired
    private HealthIndicator dbHealthIndicator;

    private MockMvc mvc;

    private EurekaHealthCheckHandler eureka;

    private long originalTimeout;

    private final List<Connection> taken = new ArrayList<>();

    @BeforeEach
    void setUp() throws SQLException {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        eureka = new EurekaHealthCheckHandler(statusAggregator);
        eureka.setApplicationContext(context);
        eureka.afterPropertiesSet();
        eureka.start();
        originalTimeout = dataSource.unwrap(HikariDataSource.class).getConnectionTimeout();
    }

    @AfterEach
    void tearDown() throws SQLException {
        try {
            closeAll(taken);
        } finally {
            taken.clear();
            HikariPoolTimeout.apply(dataSource, originalTimeout);
            eureka.stop();
        }
    }

    @Test
    @DisplayName("El indicador db es el propio, no el de Spring Boot")
    void theDbIndicatorIsOurs() {
        assertInstanceOf(DatabaseHealthIndicator.class, dbHealthIndicator);
    }

    @Test
    @DisplayName("Con el pool de los pedidos agotado, db y el agregado siguen UP")
    void anExhaustedPoolKeepsDbAndTheAggregateUp() throws SQLException {
        exhaustThePool();

        assertEquals(Status.UP, healthEndpoint.healthForPath("db").getStatus());
        assertEquals(Status.UP, healthEndpoint.health().getStatus());
    }

    @Test
    @DisplayName("Con el pool de los pedidos agotado, Eureka sigue viendo la instancia UP")
    void anExhaustedPoolKeepsTheEurekaInstanceUp() throws SQLException {
        exhaustThePool();

        assertEquals(InstanceStatus.UP, eureka.getStatus(InstanceStatus.UNKNOWN));
    }

    @Test
    @DisplayName("Con el pool de los pedidos agotado, el ping publico responde 200 UP")
    void anExhaustedPoolKeepsThePublicPingUp() throws Exception {
        exhaustThePool();

        mvc.perform(get(PING))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
    }

    /** Pide conexiones hasta que el pool contesta lo mismo que le contestaria a un pedido. */
    private void exhaustThePool() throws SQLException {
        HikariPoolTimeout.apply(dataSource, POOL_WAIT_MILLIS);
        while (true) {
            try {
                taken.add(dataSource.getConnection());
            } catch (SQLTransientConnectionException exhausted) {
                assertFalse(taken.isEmpty(), "the pool never handed out a connection");
                return;
            }
        }
    }

    /** Cierra todas aunque alguna falle, asi el pool vuelve entero para el resto del contexto. */
    private static void closeAll(List<Connection> connections) throws SQLException {
        SQLException first = null;
        for (Connection connection : connections) {
            try {
                connection.close();
            } catch (SQLException failure) {
                if (first == null) {
                    first = failure;
                } else {
                    first.addSuppressed(failure);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }
}
