package ar.edu.utn.frc.tup.p4.support;

import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MySQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;

/**
 * Base generica para los tests que necesitan el motor real: MySQL 8 con Testcontainers
 * y el esquema completo migrado por Flyway desde db/migration.
 *
 * <p>Sirve para cualquier dominio. FKs, CHECK, indices funcionales y el comportamiento
 * de zona horaria solo existen en MySQL: H2 o un mock no los demuestran.</p>
 *
 * <p>Usa la misma configuracion que AbstractMessagingIntegrationTest (Persona 8), que
 * no se toca: las migraciones corren a mano en el bloque estatico, antes de que arranque
 * el contexto, porque en tests el flywayInitializer no llega a correr antes del
 * entityManagerFactory y ddl-auto=validate fallaria con "missing table". La URL no lleva
 * useAffectedRows: lo agrega MysqlConnectionConfig, igual que en prod.</p>
 *
 * <p>El contenedor es compartido por todas las clases que la extienden. Cada clase
 * tiene que limpiar los datos que crea (ver LivesLedgerPersistenceIntegrationTest).</p>
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.show-sql=false",
        // Con el esquema real, cada linea de auditoria de cualquier flujo se guarda tambien en audit_entries.
        "app.audit.store.enabled=true"
})
@ExtendWith(TestOrganizationExtension.class)
public abstract class AbstractMySqlIntegrationTest {

    /** MySQL 8 real compartido por todas las subclases. */
    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImage.image())
            // Cada contexto de Spring cacheado mantiene su propio pool abierto contra este contenedor compartido:
            // con el limite por defecto (151) los ultimos contextos del build fallaban con "Too many connections".
            .withCommand("--log-bin-trust-function-creators=1", "--max-connections=500")
            // Datos en RAM: en Docker Desktop (WSL2) inicializar MySQL en disco puede pasar los
            // 2 min de espera por defecto. El timeout mas largo cubre una maquina cargada.
            .withTmpFs(Map.of("/var/lib/mysql", "rw"))
            .withStartupTimeoutSeconds(300);

    static {
        MYSQL.start();
        Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .load()
                .migrate();
    }

    /**
     * Crea una base vacia en este mismo MySQL, para un test que migra desde cero (por ejemplo, frena
     * Flyway en una version vieja) y no puede usar la base compartida, que ya esta migrada entera.
     * Ahorra levantar un contenedor propio. La base es solo de ese test, que la borra al terminar.
     * @param name nombre de la base, propio de la clase que la usa
     * @return la URL JDBC de esa base, para el usuario y la clave del contenedor
     * @throws SQLException si no se puede crear
     */
    public static String createEmptyDatabase(String name) throws SQLException {
        runAsRoot("DROP DATABASE IF EXISTS `" + name + "`",
                "CREATE DATABASE `" + name + "`",
                "GRANT ALL PRIVILEGES ON `" + name + "`.* TO '" + MYSQL.getUsername() + "'@'%'");
        return MYSQL.getJdbcUrl().replaceFirst("/" + MYSQL.getDatabaseName() + "(?=\\?|$)", "/" + name);
    }

    /**
     * Borra una base creada con {@link #createEmptyDatabase(String)}.
     * @param name nombre de la base
     * @throws SQLException si no se puede borrar
     */
    public static void dropDatabase(String name) throws SQLException {
        runAsRoot("DROP DATABASE IF EXISTS `" + name + "`");
    }

    /** Usuario del contenedor, el que tiene permisos sobre las bases de los tests. */
    public static String username() {
        return MYSQL.getUsername();
    }

    /** Clave del usuario del contenedor. */
    public static String password() {
        return MYSQL.getPassword();
    }

    /**
     * Cuenta las transacciones que estan esperando un lock de fila de esa tabla, en la base de los
     * tests. Sirve para que un test de concurrencia confirme que el segundo pedido llego al lock y
     * espera ahi, en vez de suponerlo por el tiempo transcurrido. Lee performance_schema como root:
     * el usuario del contenedor no tiene permiso.
     * @param table tabla cuyo lock se espera
     * @return cuantas esperas de lock hay ahora sobre esa tabla
     * @throws SQLException si no se puede consultar
     */
    public static int rowLockWaitsOn(String table) throws SQLException {
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             PreparedStatement query = root.prepareStatement("SELECT COUNT(*) FROM performance_schema.data_lock_waits w"
                     + " JOIN performance_schema.data_locks l ON l.ENGINE_LOCK_ID = w.REQUESTING_ENGINE_LOCK_ID"
                     + " WHERE l.OBJECT_SCHEMA = ? AND l.OBJECT_NAME = ?")) {
            query.setString(1, MYSQL.getDatabaseName());
            query.setString(2, table);
            try (ResultSet rows = query.executeQuery()) {
                rows.next();
                return rows.getInt(1);
            }
        }
    }

    private static void runAsRoot(String... statements) throws SQLException {
        try (Connection root = DriverManager.getConnection(MYSQL.getJdbcUrl(), "root", MYSQL.getPassword());
             Statement statement = root.createStatement()) {
            for (String sql : statements) {
                statement.execute(sql);
            }
        }
    }
}
