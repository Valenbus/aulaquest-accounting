package ar.edu.utn.frc.tup.p4.configs;

import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import javax.sql.DataSource;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** SCALE-06: one instance of the service per database. */
class InstanceLockTest {

    private static final String GET_LOCK = "SELECT GET_LOCK(?, ?)";
    private static final String HOLDS_LOCK = "SELECT IS_USED_LOCK(?) = CONNECTION_ID()";
    private static final String OWNER = "SELECT IS_USED_LOCK(?)";
    private static final String SHORT_WAIT_TIMEOUT = "SET SESSION wait_timeout = 60";

    private final DataSource pool = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final AtomicLong nanos = new AtomicLong();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final InstanceLock lock = new InstanceLock(pool, Duration.ofSeconds(90), nanos::get,
            new InstanceLockMetrics(registry));
    private ResultSet getLockResult;

    @BeforeEach
    void connect() throws SQLException {
        when(pool.getConnection()).thenReturn(connection);
        PreparedStatement getLock = mock(PreparedStatement.class);
        getLockResult = mock(ResultSet.class);
        when(connection.prepareStatement(GET_LOCK)).thenReturn(getLock);
        when(getLock.executeQuery()).thenReturn(getLockResult);
        when(getLockResult.next()).thenReturn(true);
        when(connection.prepareStatement(SHORT_WAIT_TIMEOUT)).thenReturn(mock(PreparedStatement.class));
        PreparedStatement owner = mock(PreparedStatement.class);
        ResultSet ownerRow = mock(ResultSet.class);
        when(connection.prepareStatement(OWNER)).thenReturn(owner);
        when(owner.executeQuery()).thenReturn(ownerRow);
        when(ownerRow.next()).thenReturn(true);
        when(ownerRow.getString(1)).thenReturn("77");
    }

    @AfterEach
    void stop() {
        lock.destroy();
    }

    @Test
    @DisplayName("Sin otra instancia toma el lock y conserva su sesion abierta")
    void takesTheLockWhenFree() throws SQLException {
        when(getLockResult.getInt(1)).thenReturn(1);

        lock.afterPropertiesSet();

        assertTrue(lock.held());
        verify(connection, never()).close();
        assertEquals(1.0, held(), "revision de #544: el gauge muestra que esta instancia tiene el lock");
    }

    @Test
    @DisplayName("Si otra instancia lo tiene todo el plazo, el arranque falla y dice que sesion lo tiene")
    void failsTheStartupWhileAnotherInstanceHoldsIt() throws SQLException {
        when(getLockResult.getInt(anyInt())).thenAnswer(call -> {
            nanos.addAndGet(TimeUnit.SECONDS.toNanos(5));
            return 0;
        });

        IllegalStateException failure = assertThrows(IllegalStateException.class, lock::afterPropertiesSet);

        assertTrue(failure.getMessage().contains("session 77"), failure.getMessage());
        assertFalse(lock.held());
    }

    @Test
    @DisplayName("Espera a que la instancia anterior lo suelte dentro del plazo")
    void waitsForThePreviousInstance() throws SQLException {
        when(getLockResult.getInt(1)).thenReturn(0, 0, 1);

        lock.afterPropertiesSet();

        assertTrue(lock.held());
    }

    @Test
    @DisplayName("Si el latido ve que perdio el lock y otra sesion lo tiene, deja un CRITICAL")
    void aLostLockIsCritical() throws SQLException {
        when(getLockResult.getInt(1)).thenReturn(1, 0);
        lock.afterPropertiesSet();
        PreparedStatement holds = mock(PreparedStatement.class);
        ResultSet holdsRow = mock(ResultSet.class);
        when(connection.prepareStatement(HOLDS_LOCK)).thenReturn(holds);
        when(holds.executeQuery()).thenReturn(holdsRow);
        when(holdsRow.next()).thenReturn(true);
        when(holdsRow.getInt(1)).thenReturn(0);

        try (LogCapture log = LogCapture.start(InstanceLock.class, Level.ERROR)) {
            lock.beat();
            assertEquals(1, log.lines(Level.ERROR).size());
            assertTrue(log.lines(Level.ERROR).get(0).message().startsWith("CRITICAL:"));
        }
        assertFalse(lock.held());
        assertEquals(0.0, held(), "revision de #544: perder el lock baja el gauge, no solo deja un log");
    }

    private double held() {
        return registry.get(InstanceLockMetrics.HELD).gauge().value();
    }
}
