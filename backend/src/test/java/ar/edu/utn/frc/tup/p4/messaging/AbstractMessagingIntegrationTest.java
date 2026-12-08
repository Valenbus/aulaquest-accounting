package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.support.TestOrganizationExtension;
import ar.edu.utn.frc.tup.p4.support.MySqlTestImage;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.MySQLContainer;

import java.util.Map;

/**
 * Base para los tests de mensajeria que necesitan el motor real.
 *
 * <p>H2 no sirve aca: {@code ON DUPLICATE KEY UPDATE} es sintaxis MySQL y el 1/0 sobre el
 * que se apoya la idempotencia depende de un flag del driver. Un mock no demuestra
 * ninguna de las dos cosas.</p>
 *
 * <p>La URL del contenedor no lleva {@code useAffectedRows=true} a proposito: el flag lo
 * agrega MysqlConnectionConfig, igual que en prod, y asi la suite prueba ese camino.</p>
 *
 * <p>Las migraciones se corren a mano en el bloque estatico, antes de que arranque el
 * contexto de Spring, y por eso Flyway queda deshabilitado para el contexto. No es
 * cosmetico: en este contexto de test el {@code flywayInitializer} no llega a correr
 * antes del {@code entityManagerFactory}, y con {@code ddl-auto=validate} el contexto
 * falla con "missing table" aunque Flyway este bien configurado. En el arranque normal
 * de la aplicacion el orden si se respeta, asi que es un problema del test y no del
 * perfil dev. Haciendolo aca el orden es explicito y no depende de como Spring resuelva
 * las dependencias entre beans.</p>
 */
@SpringBootTest
@TestPropertySource(properties = {
        "spring.flyway.enabled=false",
        "spring.jpa.database-platform=org.hibernate.dialect.MySQLDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.show-sql=false",
        "accounting.messaging.scheduling-enabled=false"
})
@ExtendWith(TestOrganizationExtension.class)
public abstract class AbstractMessagingIntegrationTest {

    /** MySQL 8 real contra el que corre toda la suite de mensajeria. */
    @ServiceConnection
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>(MySqlTestImage.image())
            .withCommand("--log-bin-trust-function-creators=1")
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
}
