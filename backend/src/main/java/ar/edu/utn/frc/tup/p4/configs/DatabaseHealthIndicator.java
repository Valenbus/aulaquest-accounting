package ar.edu.utn.frc.tup.p4.configs;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.SQLException;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.stereotype.Component;

// El indicador de Spring Boot pide la conexion al pool de los pedidos: con
// ese pool agotado por carga daba DOWN y Eureka sacaba la unica instancia del
// Gateway, aunque cada pedido igual respondia 503 SERVICE_BUSY. El nombre
// dbHealthIndicator apaga el de Spring Boot (docs/observability/health.md).
/**
 * Health de la base ({@code db}) con un pool propio, no el de los pedidos.
 * Solo da DOWN si MySQL no entrega una conexion valida.
 */
@Slf4j
@Component("dbHealthIndicator")
@ConditionalOnEnabledHealthIndicator("db")
public final class DatabaseHealthIndicator implements HealthIndicator, DisposableBean {

    /** Nombre del pool, para distinguirlo del de los pedidos en los logs de Hikari. */
    static final String POOL_NAME = "accounting-health";

    /** Eureka y el ping pueden consultar a la vez: dos conexiones alcanzan. */
    static final int MAX_POOL_SIZE = 2;

    /**
     * Una conexion abierta en reposo, para no abrir una nueva en cada consulta
     * del health (costo en docs/observability/health.md).
     */
    static final int MINIMUM_IDLE = 1;

    /**
     * Mas que el connectTimeout de 3 s del driver (MysqlConnectionConfig): un
     * MySQL lento pero vivo llega a entregar una conexion nueva y no da DOWN.
     */
    static final long CONNECTION_TIMEOUT_MILLIS = 4_000;

    /** Espera de la validacion que hace Hikari al entregar la conexion. */
    static final long VALIDATION_TIMEOUT_MILLIS = 1_000;

    /** Pool propio del health, fuera del de los pedidos. */
    private final HikariDataSource healthPool;

    /**
     * Arma el pool del health con la misma URL, usuario y propiedades del driver
     * que el pool de la aplicacion (incluidas las de MysqlConnectionConfig).
     * @param dataSource pool de la aplicacion, del que solo se copia la configuracion
     * @throws SQLException si el pool de la aplicacion no es de Hikari
     */
    @Autowired
    public DatabaseHealthIndicator(DataSource dataSource) throws SQLException {
        this(new HikariDataSource(healthPoolConfig(dataSource.unwrap(HikariDataSource.class))));
    }

    private DatabaseHealthIndicator(HikariDataSource pool) {
        this.healthPool = pool;
    }

    /**
     * Usa un pool del health ya armado, para los tests.
     * @param pool pool propio del health
     * @return el indicador sobre ese pool
     */
    static DatabaseHealthIndicator withHealthPool(HikariDataSource pool) {
        return new DatabaseHealthIndicator(pool);
    }

    static HikariConfig healthPoolConfig(HikariDataSource applicationPool) {
        HikariConfig config = new HikariConfig();
        config.setPoolName(POOL_NAME);
        config.setJdbcUrl(applicationPool.getJdbcUrl());
        config.setUsername(applicationPool.getUsername());
        config.setPassword(applicationPool.getPassword());
        if (applicationPool.getDriverClassName() != null) {
            config.setDriverClassName(applicationPool.getDriverClassName());
        }
        config.setDataSourceProperties(applicationPool.getDataSourceProperties());
        config.setMaximumPoolSize(MAX_POOL_SIZE);
        config.setMinimumIdle(MINIMUM_IDLE);
        config.setConnectionTimeout(CONNECTION_TIMEOUT_MILLIS);
        config.setValidationTimeout(VALIDATION_TIMEOUT_MILLIS);
        // Sin base al arrancar, el pool se crea igual: el health informa DOWN
        // y si el servicio arranca lo decide el pool de los pedidos.
        config.setInitializationFailTimeout(-1);
        return config;
    }

    /**
     * Pide una conexion al pool del health. Hikari ya la valida al entregarla
     * (isValid, con VALIDATION_TIMEOUT_MILLIS) y descarta la que no es valida,
     * asi que aca no se vuelve a validar.
     * @return UP si MySQL entrega una conexion valida; si no, DOWN con la
     *         clase del error, nunca su mensaje
     */
    @Override
    public Health health() {
        try (Connection ignored = healthPool.getConnection()) {
            return Health.up().build();
        } catch (SQLException failure) {
            log.warn("Database health check failed: {}", failure.getClass().getSimpleName());
            return Health.down().withDetail("error", failure.getClass().getSimpleName()).build();
        }
    }

    /** Cierra el pool del health junto con el contexto. */
    @Override
    public void destroy() {
        healthPool.close();
    }
}
