package ar.edu.utn.frc.tup.p4.services.messaging;

import com.zaxxer.hikari.HikariDataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Exclusion entre instancias del servicio: una sola corrida del relay a la vez.
 * Sin esto, dos instancias leen las mismas filas pendientes y pueden publicar
 * una fila posterior de una clave antes que la anterior. Usa un lock con nombre
 * de MySQL, que vive en la sesion: la conexion queda tomada toda la corrida.
 */
// MSG-04: el lock vive lo que vive la sesion. Si la instancia pierde la red con
// MySQL sin cerrar la conexion, MySQL mantiene la sesion (y el lock) hasta su
// wait_timeout, 8 h por defecto, y el outbox queda frenado. Mientras se tiene el
// lock, la sesion usa un wait_timeout corto, asi una sesion huerfana muere sola.
// Al soltarlo vuelve al valor global antes de volver al pool. Ese plazo sale del
// timeout de publicacion (revision de #540): cubre la tanda mas larga, y el relay
// llama a keepAlive entre tandas, asi una corrida larga no la deja morir a mitad.
@Component
@Slf4j
public class OutboxRelayLock {

    /** Nombre del lock, unico en el servidor MySQL. */
    public static final String LOCK_NAME = "accounting-outbox-relay";

    /** wait_timeout minimo de la sesion mientras tiene el lock, en segundos. */
    static final int MIN_SESSION_WAIT_TIMEOUT_SECONDS = 60;

    /** Margen sobre la tanda mas larga, en segundos. */
    private static final int SESSION_MARGIN_SECONDS = 10;

    /** Esperas de una tanda que caben en la sesion: envio, confirmacion y la siguiente. */
    private static final int WAVE_WAITS = 3;

    /** Cuanto tiempo seguido sin el lock merece un aviso. */
    static final Duration BUSY_WARNING_AFTER = Duration.ofMinutes(1);

    /** Cada cuanto se repite el aviso mientras siga tomado. */
    static final Duration BUSY_WARNING_EVERY = Duration.ofMinutes(5);

    /** Toma el lock sin esperar. */
    static final String GET_LOCK = "SELECT GET_LOCK(?, 0)";
    /** Suelta el lock. */
    static final String RELEASE_LOCK = "SELECT RELEASE_LOCK(?)";
    /** Id de la sesion que tiene el lock. */
    static final String IS_USED_LOCK = "SELECT IS_USED_LOCK(?)";
    /** Mantiene viva la sesion del lock entre tandas. */
    static final String KEEP_ALIVE = "SELECT 1";
    /** Devuelve la sesion al valor del servidor antes de volver al pool. */
    static final String GLOBAL_WAIT_TIMEOUT = "SET SESSION wait_timeout = @@GLOBAL.wait_timeout";

    /** Pool de conexiones del servicio. */
    private final DataSource dataSource;

    /** Reloj del aviso de lock tomado. */
    private final Clock clock;

    /** wait_timeout de la sesion mientras tiene el lock, en segundos. */
    private final int sessionWaitTimeoutSeconds;

    /** Valor de busySince cuando la ultima corrida tuvo el lock. */
    private static final Instant NOT_BUSY = Instant.MIN;

    /** Desde cuando no se consigue el lock, o NOT_BUSY si la ultima corrida lo tuvo. */
    private Instant busySince = NOT_BUSY;

    /** Ultimo aviso de lock tomado. */
    private Instant lastBusyWarning;

    /**
     * Crea el lock sobre el pool del servicio.
     * @param pool pool de conexiones del servicio
     * @param properties timeout de publicacion del relay
     */
    @Autowired
    public OutboxRelayLock(DataSource pool, MessagingProperties properties) {
        this(pool, Clock.systemUTC(), sessionWaitTimeout(properties.getPublishTimeoutSeconds()));
    }

    /**
     * Crea el lock con el plazo minimo, para los tests.
     * @param pool pool de conexiones del servicio
     */
    public OutboxRelayLock(DataSource pool) {
        this(pool, Clock.systemUTC(), MIN_SESSION_WAIT_TIMEOUT_SECONDS);
    }

    /**
     * Crea el lock con un reloj propio, para los tests.
     * @param pool pool de conexiones del servicio
     * @param busyClock reloj del aviso de lock tomado
     */
    public OutboxRelayLock(DataSource pool, Clock busyClock) {
        this(pool, busyClock, MIN_SESSION_WAIT_TIMEOUT_SECONDS);
    }

    /**
     * Crea el lock con su reloj y su wait_timeout.
     * @param pool pool de conexiones del servicio
     * @param busyClock reloj del aviso de lock tomado
     * @param sessionTimeoutSeconds wait_timeout de la sesion mientras tiene el lock
     */
    public OutboxRelayLock(DataSource pool, Clock busyClock, int sessionTimeoutSeconds) {
        this.dataSource = pool;
        this.clock = busyClock;
        this.sessionWaitTimeoutSeconds = sessionTimeoutSeconds;
    }

    /**
     * El wait_timeout de la sesion del lock para un timeout de publicacion: una
     * tanda puede esperar el envio (max.block.ms) y la confirmacion (el mismo
     * plazo mas un segundo), y la sesion queda quieta mientras tanto.
     * @param publishTimeoutSeconds publish-timeout-seconds del relay
     * @return segundos, nunca menos de 60
     */
    public static int sessionWaitTimeout(int publishTimeoutSeconds) {
        return Math.max(MIN_SESSION_WAIT_TIMEOUT_SECONDS, WAVE_WAITS * publishTimeoutSeconds + SESSION_MARGIN_SECONDS);
    }

    /**
     * Intenta tomar el lock sin esperar.
     * @return el lock tomado, o vacio si otra instancia esta corriendo o la base fallo
     */
    public synchronized Optional<Held> tryAcquire() {
        Connection connection = null;
        try {
            connection = dataSource.getConnection();
            if (call(connection, GET_LOCK)) {
                busySince = NOT_BUSY;
                shortenSession(connection, sessionWaitTimeoutSeconds);
                return Optional.of(new Held(dataSource, connection));
            }
            reportBusy(connection);
        } catch (SQLException e) {
            log.warn("No se pudo tomar el lock del relay; se saltea la corrida", e);
        }
        closeQuietly(connection);
        return Optional.empty();
    }

    // Sin el wait_timeout corto el lock igual sirve: solo vuelve el riesgo
    // de la sesion huerfana.
    private static void shortenSession(Connection connection, int seconds) {
        try {
            execute(connection, "SET SESSION wait_timeout = " + seconds);
        } catch (SQLException e) {
            log.warn("No se pudo acortar el wait_timeout de la sesion del lock del relay", e);
        }
    }

    // Con una sola instancia corriendo el relay, el lock tomado un rato
    // largo es una sesion huerfana o un relay trabado: se avisa con el id
    // de la sesion que lo tiene.
    private void reportBusy(Connection connection) {
        Instant now = clock.instant();
        if (NOT_BUSY.equals(busySince)) {
            busySince = now;
            return;
        }
        Duration busy = Duration.between(busySince, now);
        boolean warnedRecently = lastBusyWarning != null
                && Duration.between(lastBusyWarning, now).compareTo(BUSY_WARNING_EVERY) < 0;
        if (busy.compareTo(BUSY_WARNING_AFTER) < 0 || warnedRecently) {
            return;
        }
        lastBusyWarning = now;
        log.warn("El lock del relay lo tiene la sesion {} de MySQL desde hace {} s y el outbox no se publica; "
                + "si no hay otra instancia es una sesion huerfana, que muere sola en {} s o se corta con KILL",
                owner(connection), busy.toSeconds(), sessionWaitTimeoutSeconds);
    }

    private static String owner(Connection connection) {
        try (PreparedStatement statement = connection.prepareStatement(IS_USED_LOCK)) {
            statement.setString(1, LOCK_NAME);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        } catch (SQLException e) {
            return "desconocida";
        }
    }

    private static boolean call(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, LOCK_NAME);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getInt(1) == 1;
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.execute();
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("No se pudo cerrar la conexion del lock del relay", e);
        }
    }

    /** Lock tomado. Se libera al cerrarlo, y MySQL lo suelta solo si la sesion muere. */
    public static final class Held implements AutoCloseable {

        /** Pool del que salio la sesion, para descartarla si no se puede soltar. */
        private final DataSource pool;

        /** Sesion que tiene el lock. */
        private final Connection connection;

        private Held(DataSource origin, Connection session) {
            this.pool = origin;
            this.connection = session;
        }

        /**
         * Mantiene viva la sesion del lock: el relay lo llama antes de cada tanda.
         * @throws SQLException si la sesion ya no responde: el lock puede estar perdido
         */
        public void keepAlive() throws SQLException {
            execute(connection, KEEP_ALIVE);
        }

        /**
         * Libera el lock y devuelve la conexion al pool. Si no se pudo soltar, la
         * conexion se descarta: volveria al pool con el lock tomado (MSG-10).
         */
        @Override
        public void close() {
            try {
                if (!call(connection, RELEASE_LOCK)) {
                    log.warn("RELEASE_LOCK no solto el lock del relay; se descarta la conexion");
                    evict();
                    return;
                }
                execute(connection, GLOBAL_WAIT_TIMEOUT);
            } catch (SQLException e) {
                log.warn("No se pudo liberar el lock del relay; se descarta la conexion y MySQL lo suelta "
                        + "al cerrar la sesion", e);
                evict();
                return;
            }
            closeQuietly(connection);
        }

        // Hikari la cierra de verdad en vez de devolverla: la sesion muere
        // y MySQL suelta el lock.
        private void evict() {
            try {
                if (pool.isWrapperFor(HikariDataSource.class)) {
                    pool.unwrap(HikariDataSource.class).evictConnection(connection);
                    return;
                }
            } catch (SQLException e) {
                log.warn("No se pudo descartar la conexion del lock del relay", e);
            }
            closeQuietly(connection);
        }
    }
}
