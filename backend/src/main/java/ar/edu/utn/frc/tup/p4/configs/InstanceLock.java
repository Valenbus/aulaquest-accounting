package ar.edu.utn.frc.tup.p4.configs;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;
import javax.sql.DataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.beans.factory.InitializingBean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

// SCALE-06 y JOB-02: "una sola instancia en la mesh a la vez" estaba escrito,
// pero nada lo hacia cumplir. Con dos instancias, el relay ya se coordinaba
// (su propio lock), pero los demas jobs duplicaban lineas, metricas y
// auditoria, y agregar replicas no sumaba capacidad (3 particiones por
// topico). Esto lo hace cumplir: al arrancar, antes de que arranquen los
// listeners y el scheduler, la instancia toma un lock con nombre de MySQL en
// una conexion propia y lo tiene mientras vive. Si otra lo tiene, espera
// hasta acquireTimeout (un deploy que reemplaza la vieja) y, si no lo
// consigue, el arranque falla con un mensaje claro. La sesion usa un
// wait_timeout corto y un latido la mantiene viva: si la instancia pierde la
// red sin cerrar la conexion, la sesion huerfana muere en ese plazo y la
// instancia nueva puede arrancar. Si el latido pierde el lock, queda un
// CRITICAL y se intenta volver a tomarlo: el servicio sigue atendiendo,
// porque cortar el trafico por esto seria peor que dos instancias un rato.
/**
 * Lets only one instance of the service run against the database.
 */
@Slf4j
@Component
@ConditionalOnProperty(name = "app.instance-lock.enabled", havingValue = "true")
public class InstanceLock implements InitializingBean, DisposableBean {

    /** Nombre del lock, unico en el servidor MySQL. */
    public static final String LOCK_NAME = "accounting-service-instance";

    /** wait_timeout de la sesion del lock: una sesion huerfana muere en este plazo. */
    static final int SESSION_WAIT_TIMEOUT_SECONDS = 60;

    /** Cada cuanto el latido mantiene viva la sesion y confirma que sigue con el lock. */
    static final Duration HEARTBEAT_EVERY = Duration.ofSeconds(20);

    /** Espera de cada GET_LOCK, menor que el socketTimeout (60 s). */
    private static final int ATTEMPT_SECONDS = 5;

    /** Takes the lock, waiting up to the given seconds. */
    private static final String GET_LOCK = "SELECT GET_LOCK(?, ?)";
    /** Whether this session still holds the lock. */
    private static final String HOLDS_LOCK = "SELECT IS_USED_LOCK(?) = CONNECTION_ID()";
    /** Id of the MySQL session that holds the lock. */
    private static final String OWNER = "SELECT IS_USED_LOCK(?)";
    /** Lets an orphan session of the lock die in SESSION_WAIT_TIMEOUT_SECONDS. */
    private static final String SHORT_WAIT_TIMEOUT = "SET SESSION wait_timeout = " + SESSION_WAIT_TIMEOUT_SECONDS;

    /** Pool propio de una conexion: la del lock no le quita una al de los pedidos. */
    private final DataSource lockPool;

    /** Cuanto se espera, al arrancar, a que la otra instancia suelte el lock. */
    private final Duration acquireTimeout;

    /** Reloj de esa espera, en nanosegundos. */
    private final LongSupplier nanoClock;

    /** Si esta instancia tiene el lock, para el dashboard y las alertas. */
    private final InstanceLockMetrics metrics;

    /** Hilo del latido. */
    private final ScheduledExecutorService heartbeat = Executors.newSingleThreadScheduledExecutor(task -> {
        Thread thread = new Thread(task, "instance-lock-heartbeat");
        thread.setDaemon(true);
        return thread;
    });

    /** Sesion que tiene el lock; vacia si se perdio. */
    private final AtomicReference<Connection> session = new AtomicReference<>();

    /**
     * Arma el lock con un pool propio de una conexion, copiado del de la aplicacion.
     * @param dataSource pool de la aplicacion, del que solo se copia la configuracion
     * @param timeout cuanto esperar al arrancar (app.instance-lock.acquire-timeout)
     * @param registry registro de Micrometer de la aplicacion
     * @throws SQLException si el pool de la aplicacion no es de Hikari
     */
    @Autowired
    public InstanceLock(DataSource dataSource,
                        @Value("${app.instance-lock.acquire-timeout:90s}") Duration timeout,
                        MeterRegistry registry) throws SQLException {
        this(new HikariDataSource(lockPoolConfig(dataSource.unwrap(HikariDataSource.class))), timeout,
                System::nanoTime, new InstanceLockMetrics(registry));
    }

    /**
     * Arma el lock sobre una fuente de conexiones dada, para los tests.
     * @param pool de donde sale la sesion del lock
     * @param timeout cuanto esperar al arrancar
     * @param clock reloj de esa espera, en nanosegundos
     * @param lockMetrics si esta instancia tiene el lock
     */
    public InstanceLock(DataSource pool, Duration timeout, LongSupplier clock, InstanceLockMetrics lockMetrics) {
        this.lockPool = pool;
        this.acquireTimeout = timeout;
        this.nanoClock = clock;
        this.metrics = lockMetrics;
    }

    static HikariConfig lockPoolConfig(HikariDataSource applicationPool) {
        HikariConfig config = new HikariConfig();
        config.setPoolName("accounting-instance-lock");
        config.setJdbcUrl(applicationPool.getJdbcUrl());
        config.setUsername(applicationPool.getUsername());
        config.setPassword(applicationPool.getPassword());
        if (applicationPool.getDriverClassName() != null) {
            config.setDriverClassName(applicationPool.getDriverClassName());
        }
        config.setDataSourceProperties(applicationPool.getDataSourceProperties());
        config.setMaximumPoolSize(1);
        config.setMinimumIdle(0);
        return config;
    }

    /**
     * Toma el lock antes de que arranquen los listeners y el scheduler.
     * @throws IllegalStateException si otra instancia lo tiene durante todo el plazo
     */
    @Override
    public void afterPropertiesSet() {
        long deadline = nanoClock.getAsLong() + acquireTimeout.toNanos();
        String owner = null;
        while (session.get() == null) {
            try {
                session.set(tryTake(ATTEMPT_SECONDS));
                if (session.get() == null) {
                    owner = ownerOf();
                }
            } catch (SQLException e) {
                throw new IllegalStateException("Could not take the instance lock of accounting-service", e);
            }
            if (session.get() == null && nanoClock.getAsLong() - deadline >= 0) {
                throw new IllegalStateException("Another instance of accounting-service holds the instance lock "
                        + "(MySQL session " + owner + ") after " + acquireTimeout.toSeconds() + " s: only one "
                        + "instance may run at a time (CLAUDE.md). Stop the other one, or wait "
                        + SESSION_WAIT_TIMEOUT_SECONDS + " s if it died without closing its connection");
            }
        }
        metrics.record(true);
        log.info("Instance lock taken: this is the only accounting-service instance on this database");
        long every = HEARTBEAT_EVERY.toMillis();
        heartbeat.scheduleWithFixedDelay(this::beat, every, every, TimeUnit.MILLISECONDS);
    }

    // Una sesion con el lock, o null si lo tiene otra.
    // The connection stays open only when it holds the lock.
    private Connection tryTake(int waitSeconds) throws SQLException {
        Connection connection = lockPool.getConnection();
        try {
            if (!getLock(connection, waitSeconds)) {
                connection.close();
                return null;
            }
            try (PreparedStatement statement = connection.prepareStatement(SHORT_WAIT_TIMEOUT)) {
                statement.execute();
            }
            return connection;
        } catch (SQLException | RuntimeException e) {
            closeQuietly(connection);
            throw e;
        }
    }

    private static boolean getLock(Connection connection, int waitSeconds) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(GET_LOCK)) {
            statement.setString(1, LOCK_NAME);
            statement.setInt(2, waitSeconds);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getInt(1) == 1;
            }
        }
    }

    private String ownerOf() {
        try (Connection connection = lockPool.getConnection();
             PreparedStatement statement = connection.prepareStatement(OWNER)) {
            statement.setString(1, LOCK_NAME);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? result.getString(1) : null;
            }
        } catch (SQLException e) {
            return "unknown";
        }
    }

    /**
     * Mantiene viva la sesion y confirma que sigue con el lock; si lo perdio,
     * intenta volver a tomarlo.
     */
    synchronized void beat() {
        if (session.get() != null && stillHolds()) {
            return;
        }
        metrics.record(false);
        closeQuietly(session.getAndSet(null));
        try {
            session.set(tryTake(0));
        } catch (SQLException e) {
            log.error("CRITICAL: the instance lock was lost and could not be taken again; another instance "
                    + "may start", e);
            return;
        }
        if (session.get() == null) {
            log.error("CRITICAL: the instance lock was lost and MySQL session {} holds it now: two instances of "
                    + "accounting-service may be running", ownerOf());
        } else {
            metrics.record(true);
            log.warn("The instance lock was lost and taken again");
        }
    }

    private boolean stillHolds() {
        try (PreparedStatement statement = session.get().prepareStatement(HOLDS_LOCK)) {
            statement.setString(1, LOCK_NAME);
            try (ResultSet result = statement.executeQuery()) {
                return result.next() && result.getInt(1) == 1;
            }
        } catch (SQLException e) {
            return false;
        }
    }

    /**
     * Tells whether this instance holds the lock right now.
     * @return true while the session with the lock is alive
     */
    public synchronized boolean held() {
        return session.get() != null;
    }

    /** Suelta el lock al apagar: MySQL lo libera al cerrarse la sesion. */
    @Override
    // The pool is closed here, at the end of its life: it is not a leak.
    @SuppressWarnings("PMD.CloseResource")
    public synchronized void destroy() {
        heartbeat.shutdownNow();
        closeQuietly(session.getAndSet(null));
        metrics.record(false);
        if (lockPool instanceof HikariDataSource pool) {
            pool.close();
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            log.warn("Could not close the session of the instance lock", e);
        }
    }
}
