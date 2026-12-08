package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Los timeouts de MysqlConnectionConfig llegan a la sesion real de MySQL: un
 * lock de fila tomado por otro se espera 5 s, no los 50 s del default de InnoDB
 * (plan de resiliencia, 6.1).
 */
class MysqlTimeoutsIntegrationTest extends AbstractMySqlIntegrationTest {

    /** Codigo de MySQL de "Lock wait timeout exceeded". */
    private static final int LOCK_WAIT_TIMEOUT = 1205;

    /** Una fila que siempre existe: la primera migracion. */
    private static final String LOCK_ONE_ROW =
            "SELECT installed_rank FROM flyway_schema_history WHERE installed_rank = 1 FOR UPDATE";

    @Autowired
    private DataSource dataSource;

    @Test
    void everySessionWaitsFiveSecondsForARowLock() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             Statement statement = connection.createStatement();
             ResultSet result = statement.executeQuery("SELECT @@SESSION.innodb_lock_wait_timeout")) {
            assertTrue(result.next());
            assertEquals(5, result.getInt(1));
        }
    }

    @Test
    void aRowLockedByAnotherTransactionFailsFastInsteadOfWaitingFiftySeconds() throws SQLException {
        try (Connection holder = dataSource.getConnection(); Connection waiter = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            waiter.setAutoCommit(false);
            try (Statement locking = holder.createStatement(); Statement blocked = waiter.createStatement()) {
                locking.executeQuery(LOCK_ONE_ROW).close();

                Instant start = Instant.now();
                SQLException timeout = assertThrows(SQLException.class, () -> blocked.executeQuery(LOCK_ONE_ROW));
                Duration waited = Duration.between(start, Instant.now());

                assertEquals(LOCK_WAIT_TIMEOUT, timeout.getErrorCode(), timeout.getMessage());
                assertTrue(waited.compareTo(Duration.ofSeconds(15)) < 0, "waited " + waited);
            } finally {
                waiter.rollback();
                holder.rollback();
            }
        }
    }
}
