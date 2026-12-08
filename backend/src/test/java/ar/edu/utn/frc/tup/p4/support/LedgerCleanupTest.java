package ar.edu.utn.frc.tup.p4.support;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.SQLStateSQLExceptionTranslator;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The guarantee of LedgerCleanup on a simulated connection: the variable goes back to NULL after
 * the delete, also when it fails, and a failing reset never hides why the delete failed (review
 * of #549).
 */
class LedgerCleanupTest {

    // Any statement: the connection is simulated, and a ledger name here
    // would trip LedgerCleanupVariableTest.
    private static final String DELETE = "DELETE FROM some_table WHERE account_id = ?";
    private static final String ENABLE = "SET " + LedgerCleanup.CLEANUP_VARIABLE + " = 1";
    private static final String RESET = "SET " + LedgerCleanup.CLEANUP_VARIABLE + " = NULL";

    private final Connection connection = mock(Connection.class);
    private final Statement statement = mock(Statement.class);
    private final PreparedStatement delete = mock(PreparedStatement.class);
    private JdbcTemplate jdbc;

    @BeforeEach
    void aConnection() throws SQLException {
        DataSource dataSource = mock(DataSource.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.createStatement()).thenReturn(statement);
        when(connection.prepareStatement(anyString())).thenReturn(delete);
        jdbc = new JdbcTemplate(dataSource);
        // Without it the template reads the database metadata to translate
        // an error.
        jdbc.setExceptionTranslator(new SQLStateSQLExceptionTranslator());
    }

    @Test
    void aDeleteRunsBetweenEnablingAndResettingTheVariable() throws SQLException {
        when(delete.executeUpdate()).thenReturn(3);

        assertEquals(3, LedgerCleanup.delete(jdbc, DELETE, "account-1"));

        var order = inOrder(statement, delete);
        order.verify(statement).execute(ENABLE);
        order.verify(delete).setObject(1, "account-1");
        order.verify(delete).executeUpdate();
        order.verify(statement).execute(RESET);
    }

    @Test
    void aFailedDeleteStillResetsAndKeepsItsCauseWithTheResetFailureSuppressed() throws SQLException {
        SQLException deleteFailure = new SQLException("trigger rejected the delete");
        SQLException resetFailure = new SQLException("connection lost");
        when(delete.executeUpdate()).thenThrow(deleteFailure);
        doThrow(resetFailure).when(statement).execute(RESET);

        RuntimeException thrown = assertThrows(RuntimeException.class,
                () -> LedgerCleanup.delete(jdbc, DELETE, "account-1"));

        assertSame(deleteFailure, thrown.getCause());
        assertArrayEquals(new Throwable[] {resetFailure}, deleteFailure.getSuppressed());
        verify(statement).execute(RESET);
    }

    @Test
    void anErrorDuringTheDeleteAlsoResetsTheVariable() throws SQLException {
        AssertionError error = new AssertionError("broken inside the driver");
        when(delete.executeUpdate()).thenThrow(error);

        assertSame(error, assertThrows(AssertionError.class, () -> LedgerCleanup.delete(jdbc, DELETE)));

        verify(statement).execute(RESET);
    }
}
