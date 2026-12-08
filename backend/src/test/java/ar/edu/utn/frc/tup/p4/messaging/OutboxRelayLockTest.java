package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayLock;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * El lock con nombre de MySQL que evita que dos instancias publiquen el mismo
 * outbox. Con JDBC simulado, para forzar las fallas de la base: tomar, cerrar
 * y soltar el lock nunca rompen la corrida, como mucho la saltean.
 */
class OutboxRelayLockTest {

    private static final String GET_LOCK = "SELECT GET_LOCK(?, 0)";
    private static final String RELEASE_LOCK = "SELECT RELEASE_LOCK(?)";

    private static final String SHORT_WAIT_TIMEOUT = "SET SESSION wait_timeout = 60";
    private static final String GLOBAL_WAIT_TIMEOUT = "SET SESSION wait_timeout = @@GLOBAL.wait_timeout";
    private static final String IS_USED_LOCK = "SELECT IS_USED_LOCK(?)";
    private static final Instant START = Instant.parse("2026-11-19T12:00:00Z");

    private final DataSource dataSource = mock(DataSource.class);
    private final Connection connection = mock(Connection.class);
    private final AtomicReference<Instant> now = new AtomicReference<>(START);
    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now.get();
        }
    };
    private final OutboxRelayLock relayLock = new OutboxRelayLock(dataSource, clock);
    private PreparedStatement shortWaitTimeout;
    private PreparedStatement globalWaitTimeout;

    @BeforeEach
    void connect() throws SQLException {
        when(dataSource.getConnection()).thenReturn(connection);
        shortWaitTimeout = mock(PreparedStatement.class);
        globalWaitTimeout = mock(PreparedStatement.class);
        when(connection.prepareStatement(SHORT_WAIT_TIMEOUT)).thenReturn(shortWaitTimeout);
        when(connection.prepareStatement(GLOBAL_WAIT_TIMEOUT)).thenReturn(globalWaitTimeout);
    }

    @Test
    @DisplayName("MSG-04: con el lock tomado la sesion usa un wait_timeout corto, y al soltarlo vuelve al global")
    void theSessionOfTheLockHasAShortWaitTimeout() throws SQLException {
        answer(GET_LOCK, 1);
        answer(RELEASE_LOCK, 1);

        OutboxRelayLock.Held held = relayLock.tryAcquire().orElseThrow();
        verify(shortWaitTimeout).execute();
        held.close();

        verify(globalWaitTimeout).execute();
        verify(connection).close();
    }

    @Test
    @DisplayName("Revision de #540: el wait_timeout de la sesion sale del timeout de publicacion, con 60 s de piso")
    void theSessionTimeoutFollowsThePublishTimeout() throws SQLException {
        assertEquals(60, OutboxRelayLock.sessionWaitTimeout(10));
        assertEquals(190, OutboxRelayLock.sessionWaitTimeout(60));
        PreparedStatement longer = mock(PreparedStatement.class);
        when(connection.prepareStatement("SET SESSION wait_timeout = 190")).thenReturn(longer);
        answer(GET_LOCK, 1);

        new OutboxRelayLock(dataSource, clock, OutboxRelayLock.sessionWaitTimeout(60)).tryAcquire().orElseThrow();

        verify(longer).execute();
    }

    @Test
    @DisplayName("Revision de #540: keepAlive hace una consulta en la sesion del lock, asi no queda quieta")
    void keepAliveQueriesTheSessionOfTheLock() throws SQLException {
        answer(GET_LOCK, 1);
        PreparedStatement ping = mock(PreparedStatement.class);
        when(connection.prepareStatement("SELECT 1")).thenReturn(ping);

        relayLock.tryAcquire().orElseThrow().keepAlive();

        verify(ping).execute();
    }

    @Test
    @DisplayName("MSG-04: un minuto seguido sin el lock deja un WARN con la sesion que lo tiene, no uno por corrida")
    void aLockBusyForLongIsReportedOnce() throws SQLException {
        answer(GET_LOCK, 0);
        PreparedStatement owner = mock(PreparedStatement.class);
        ResultSet ownerRow = mock(ResultSet.class);
        when(connection.prepareStatement(IS_USED_LOCK)).thenReturn(owner);
        when(owner.executeQuery()).thenReturn(ownerRow);
        when(ownerRow.next()).thenReturn(true);
        when(ownerRow.getString(1)).thenReturn("4242");

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayLock.class, Level.WARN)) {
            relayLock.tryAcquire();
            now.set(START.plusSeconds(30));
            relayLock.tryAcquire();
            now.set(START.plusSeconds(61));
            relayLock.tryAcquire();
            now.set(START.plusSeconds(120));
            relayLock.tryAcquire();
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("sesion 4242"), warnings.get(0).message());
    }

    @Test
    @DisplayName("MSG-04: tomar el lock reinicia la cuenta del aviso")
    void takingTheLockResetsTheBusyWindow() throws SQLException {
        PreparedStatement getLock = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(connection.prepareStatement(GET_LOCK)).thenReturn(getLock);
        when(getLock.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getInt(1)).thenReturn(0, 1, 0);

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayLock.class, Level.WARN)) {
            relayLock.tryAcquire();
            now.set(START.plusSeconds(50));
            relayLock.tryAcquire();
            now.set(START.plusSeconds(70));
            relayLock.tryAcquire();
            warnings = log.lines(Level.WARN);
        }

        assertTrue(warnings.isEmpty(), warnings.toString());
    }

    @Test
    @DisplayName("MSG-10: si RELEASE_LOCK falla, Hikari descarta la conexion en vez de devolverla con el lock")
    void failingReleaseEvictsTheConnection() throws SQLException {
        HikariDataSource hikari = mock(HikariDataSource.class);
        when(dataSource.isWrapperFor(HikariDataSource.class)).thenReturn(true);
        when(dataSource.unwrap(HikariDataSource.class)).thenReturn(hikari);
        answer(GET_LOCK, 1);
        OutboxRelayLock.Held held = relayLock.tryAcquire().orElseThrow();
        when(connection.prepareStatement(RELEASE_LOCK)).thenThrow(new SQLException("Lock wait timeout"));

        assertDoesNotThrow(held::close);

        verify(hikari).evictConnection(connection);
        verify(connection, never()).close();
        verify(globalWaitTimeout, never()).execute();
    }

    @Test
    @DisplayName("MSG-10: RELEASE_LOCK = 0 (la sesion ya no lo tenia) tambien descarta la conexion")
    void releaseThatDidNotReleaseEvicts() throws SQLException {
        HikariDataSource hikari = mock(HikariDataSource.class);
        when(dataSource.isWrapperFor(HikariDataSource.class)).thenReturn(true);
        when(dataSource.unwrap(HikariDataSource.class)).thenReturn(hikari);
        answer(GET_LOCK, 1);
        answer(RELEASE_LOCK, 0);

        relayLock.tryAcquire().orElseThrow().close();

        verify(hikari).evictConnection(connection);
    }

    /** Prepara la consulta y devuelve el valor que contestaria MySQL. */
    private PreparedStatement answer(String sql, Integer value) throws SQLException {
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(connection.prepareStatement(sql)).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(value != null);
        if (value != null) {
            when(result.getInt(1)).thenReturn(value);
        }
        return statement;
    }

    @Test
    @DisplayName("GET_LOCK = 1 toma el lock con su nombre y deja la conexion abierta mientras se publica")
    void acquiredLockKeepsItsConnectionOpen() throws SQLException {
        PreparedStatement statement = answer(GET_LOCK, 1);

        Optional<OutboxRelayLock.Held> held = relayLock.tryAcquire();

        assertTrue(held.isPresent());
        verify(statement).setString(1, OutboxRelayLock.LOCK_NAME);
        verify(connection, never()).close();
    }

    @Test
    @DisplayName("GET_LOCK = 0 (otra instancia lo tiene) no toma el lock y devuelve la conexion al pool")
    void busyLockReturnsTheConnection() throws SQLException {
        answer(GET_LOCK, 0);

        assertTrue(relayLock.tryAcquire().isEmpty());
        verify(connection).close();
    }

    @Test
    @DisplayName("Sin fila de respuesta tampoco se considera tomado")
    void noResultRowIsNotAcquired() throws SQLException {
        answer(GET_LOCK, null);

        assertTrue(relayLock.tryAcquire().isEmpty());
        verify(connection).close();
    }

    @Test
    @DisplayName("Si la base no da conexion, se saltea la corrida con un WARN, sin lanzar")
    void noConnectionSkipsTheRun() throws SQLException {
        when(dataSource.getConnection()).thenThrow(new SQLException("Communications link failure"));

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayLock.class, Level.WARN)) {
            assertTrue(relayLock.tryAcquire().isEmpty());
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("se saltea la corrida"), warnings.get(0).message());
    }

    @Test
    @DisplayName("Si GET_LOCK falla, se saltea la corrida y la conexion igual se cierra")
    void failingGetLockClosesTheConnection() throws SQLException {
        when(connection.prepareStatement(GET_LOCK)).thenThrow(new SQLException("Lock wait timeout"));

        assertTrue(relayLock.tryAcquire().isEmpty());
        verify(connection).close();
    }

    @Test
    @DisplayName("Si cerrar la conexion tambien falla, queda un WARN y la corrida sigue salteada sin lanzar")
    void failingCloseIsOnlyAWarning() throws SQLException {
        answer(GET_LOCK, 0);
        doThrow(new SQLException("connection already closed")).when(connection).close();

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayLock.class, Level.WARN)) {
            assertTrue(relayLock.tryAcquire().isEmpty());
            warnings = log.lines(Level.WARN);
        }

        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("No se pudo cerrar la conexion"), warnings.get(0).message());
    }

    @Test
    @DisplayName("Al soltarlo hace RELEASE_LOCK con su nombre y cierra la conexion")
    void releaseRunsReleaseLockAndCloses() throws SQLException {
        answer(GET_LOCK, 1);
        PreparedStatement release = answer(RELEASE_LOCK, 1);
        OutboxRelayLock.Held held = relayLock.tryAcquire().orElseThrow();

        held.close();

        verify(release).setString(1, OutboxRelayLock.LOCK_NAME);
        verify(connection).close();
    }

    @Test
    @DisplayName("Si RELEASE_LOCK falla, no lanza: la conexion se cierra igual y MySQL suelta el lock con la sesion")
    void failingReleaseStillClosesTheConnection() throws SQLException {
        answer(GET_LOCK, 1);
        OutboxRelayLock.Held held = relayLock.tryAcquire().orElseThrow();
        when(connection.prepareStatement(RELEASE_LOCK)).thenThrow(new SQLException("server has gone away"));

        List<LogCapture.Line> warnings;
        try (LogCapture log = LogCapture.start(OutboxRelayLock.class, Level.WARN)) {
            assertDoesNotThrow(held::close);
            warnings = log.lines(Level.WARN);
        }

        verify(connection).close();
        assertEquals(1, warnings.size());
        assertTrue(warnings.get(0).message().contains("MySQL lo suelta al cerrar la sesion"),
                warnings.get(0).message());
    }
}
