package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import javax.sql.DataSource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;

/**
 * Frena el arranque si la conexion a MySQL no se comporta como hace falta.
 * Prueba el efecto real y no la configuracion: un duplicado tiene que dar 0
 * y la sesion tiene que estar en UTC. Corre antes de que arranquen los jobs.
 * Espera a Flyway. Con otro motor (H2 en tests) no hace nada.
 */
@Component
@DependsOnDatabaseInitialization
@RequiredArgsConstructor
@Slf4j
public class MysqlConnectionGuard implements InitializingBean {

    /** Nombre que informa el driver cuando el motor es MySQL. */
    private static final String MYSQL_PRODUCT = "MySQL";

    /** event_id de la fila de prueba; nunca se confirma, se deshace siempre. */
    private static final String PROBE_EVENT_ID = "00000000-0000-0000-0000-00000000fffe";

    /** Probe insert for global event idempotency. */
    private static final String PROBE_INSERT = "INSERT INTO processed_events ("
            + "organization_id, event_id, event_type, source_service, processed_at, "
            + "created_user, last_updated_user, is_active) "
            + "VALUES (NULL, '" + PROBE_EVENT_ID
            + "', '" + ProcessedEventRepository.GLOBAL_EVENT_TYPE + "', 'tema-08-accounting-service', NOW(6), "
            + "'" + SystemActor.SYSTEM_USER_ID + "', '" + SystemActor.SYSTEM_USER_ID + "', TRUE) "
            + "ON DUPLICATE KEY UPDATE event_id = event_id";

    /** Diferencia en segundos entre la hora de la sesion y la hora UTC. */
    private static final String SESSION_OFFSET_QUERY =
            "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(), NOW())";

    /** Conexion del servicio, la misma que usan los repositorios. */
    private final DataSource dataSource;

    /**
     * Verifica la conexion al levantar el contexto.
     * @throws SQLException si la base no responde
     */
    @Override
    public void afterPropertiesSet() throws SQLException {
        try (Connection connection = dataSource.getConnection()) {
            if (!MYSQL_PRODUCT.equals(connection.getMetaData().getDatabaseProductName())) {
                return;
            }
            checkDuplicateReportsZero(connection);
            checkSessionIsUtc(connection);
        }
    }

    private void checkDuplicateReportsZero(Connection connection) throws SQLException {
        boolean autoCommit = connection.getAutoCommit();
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            statement.executeUpdate(PROBE_INSERT);
            int duplicate = statement.executeUpdate(PROBE_INSERT);
            if (duplicate != 0) {
                log.error("La conexion no tiene useAffectedRows=true: la idempotencia no funcionaria");
                throw new IllegalStateException("Un duplicado en processed_events informa "
                        + duplicate + " filas en lugar de 0. Falta useAffectedRows=true en la conexion "
                        + "(o la URL lo pisa con false): sin el, cada mensaje repetido se procesaria dos veces.");
            }
        } finally {
            connection.rollback();
            connection.setAutoCommit(autoCommit);
        }
    }

    private void checkSessionIsUtc(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery(SESSION_OFFSET_QUERY)) {
            if (!result.next()) {
                throw new IllegalStateException("MySQL no devolvio la hora de la sesion");
            }
            long offsetSeconds = result.getLong(1);
            if (offsetSeconds != 0) {
                log.error("La sesion de MySQL no esta en UTC (desfase de {} segundos)", offsetSeconds);
                throw new IllegalStateException("La sesion de MySQL tiene un desfase de " + offsetSeconds
                        + " segundos respecto de UTC. Las fechas que pone la base se leerian corridas.");
            }
        }
    }
}
