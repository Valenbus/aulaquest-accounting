package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * El indicador db con su pool propio: UP con una base que entrega conexiones,
 * DOWN (con la clase del error, sin su mensaje) con una que no, la configuracion
 * copiada del pool de la aplicacion sin sus limites, el cierre del pool y el flag
 * management.health.db.enabled. Que no comparte el pool de los pedidos lo prueba
 * ExhaustedPoolHealthMySqlIntegrationTest.
 */
class DatabaseHealthIndicatorTest {

    private static HikariDataSource applicationPool(String url) {
        // Sin arrancar: el indicador solo lee su configuracion.
        HikariDataSource pool = new HikariDataSource();
        pool.setJdbcUrl(url);
        pool.setUsername("sa");
        pool.setPassword("");
        pool.setMaximumPoolSize(15);
        pool.setConnectionTimeout(3_000);
        pool.addDataSourceProperty("someDriverProperty", "kept");
        return pool;
    }

    @Test
    @DisplayName("Copia URL, usuario y propiedades del driver, con su propio nombre, tamano y esperas")
    void copiesTheConnectionButNotThePoolLimits() {
        HikariConfig config = DatabaseHealthIndicator.healthPoolConfig(applicationPool("jdbc:h2:mem:copy"));

        assertEquals("jdbc:h2:mem:copy", config.getJdbcUrl());
        assertEquals("sa", config.getUsername());
        assertEquals("kept", config.getDataSourceProperties().getProperty("someDriverProperty"));
        assertEquals(DatabaseHealthIndicator.POOL_NAME, config.getPoolName());
        assertEquals(DatabaseHealthIndicator.MAX_POOL_SIZE, config.getMaximumPoolSize());
        assertEquals(DatabaseHealthIndicator.MINIMUM_IDLE, config.getMinimumIdle());
        assertEquals(DatabaseHealthIndicator.CONNECTION_TIMEOUT_MILLIS, config.getConnectionTimeout());
        assertEquals(DatabaseHealthIndicator.VALIDATION_TIMEOUT_MILLIS, config.getValidationTimeout());
    }

    @Test
    @DisplayName("La espera de una conexion supera el connectTimeout del driver")
    void waitsLongerThanTheDriverConnectTimeout() {
        long driverConnectTimeout = Long.parseLong(
                MysqlConnectionConfig.TIMEOUT_PROPERTIES.get("connectTimeout"));
        assertTrue(DatabaseHealthIndicator.CONNECTION_TIMEOUT_MILLIS > driverConnectTimeout);
    }

    @Test
    @DisplayName("Con una base que entrega conexiones, informa UP")
    void aReachableDatabaseIsUp() throws SQLException {
        DatabaseHealthIndicator indicator = new DatabaseHealthIndicator(
                applicationPool("jdbc:h2:mem:health-up;DB_CLOSE_DELAY=-1"));
        try {
            assertEquals(Status.UP, indicator.health().getStatus());
        } finally {
            indicator.destroy();
        }
    }

    @Test
    @DisplayName("Sin base, informa DOWN con la clase del error y deja un WARN sin el mensaje")
    void anUnreachableDatabaseIsDown() throws SQLException {
        DatabaseHealthIndicator indicator = new DatabaseHealthIndicator(
                applicationPool("jdbc:h2:mem:health-missing;IFEXISTS=TRUE"));
        try (LogCapture captured = LogCapture.start(DatabaseHealthIndicator.class, Level.WARN)) {
            Health health = indicator.health();

            assertEquals(Status.DOWN, health.getStatus());
            String error = SQLTransientConnectionException.class.getSimpleName();
            assertEquals(error, health.getDetails().get("error"));
            assertEquals(1, captured.lines(Level.WARN).size());
            String line = captured.lines(Level.WARN).get(0).message();
            assertEquals("Database health check failed: " + error, line);
        } finally {
            indicator.destroy();
        }
    }

    @Test
    @DisplayName("destroy cierra el pool del health")
    void destroyClosesTheHealthPool() {
        HikariDataSource healthPool = new HikariDataSource(
                DatabaseHealthIndicator.healthPoolConfig(applicationPool("jdbc:h2:mem:health-close")));
        DatabaseHealthIndicator indicator = DatabaseHealthIndicator.withHealthPool(healthPool);

        indicator.destroy();

        assertTrue(healthPool.isClosed());
    }

    @Test
    @DisplayName("management.health.db.enabled=false no registra el indicador")
    void theDbFlagTurnsTheIndicatorOff() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(DataSource.class, () -> applicationPool("jdbc:h2:mem:health-flag;DB_CLOSE_DELAY=-1"))
                .withUserConfiguration(DatabaseHealthIndicator.class);

        runner.withPropertyValues("management.health.db.enabled=false")
                .run(context -> assertThat(context).doesNotHaveBean(DatabaseHealthIndicator.class));
        runner.run(context -> assertThat(context).hasSingleBean(DatabaseHealthIndicator.class));
    }
}
