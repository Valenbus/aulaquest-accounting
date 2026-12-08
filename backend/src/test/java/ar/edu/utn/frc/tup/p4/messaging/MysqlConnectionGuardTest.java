package ar.edu.utn.frc.tup.p4.messaging;

import ar.edu.utn.frc.tup.p4.configs.MysqlConnectionGuard;
import com.zaxxer.hikari.HikariDataSource;
import javax.sql.DataSource;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protecciones de la conexion a MySQL: que el pool del servicio las tenga aunque la URL
 * no las traiga (como en prod) y que el arranque se frene si faltan.
 */
class MysqlConnectionGuardTest extends AbstractMessagingIntegrationTest {

    @Autowired
    private DataSource dataSource;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    private static DataSource rawDataSource(String urlParams) {
        return new DriverManagerDataSource(
                MYSQL.getJdbcUrl() + "?" + urlParams, MYSQL.getUsername(), MYSQL.getPassword());
    }

    @Test
    @DisplayName("El pool agrega las propiedades aunque la URL no las traiga")
    void servicePoolGetsTheDriverPropertiesWithoutThemInTheUrl() {
        HikariDataSource pool = assertInstanceOf(HikariDataSource.class, dataSource);

        assertTrue(!pool.getJdbcUrl().contains("useAffectedRows"), "la URL del contenedor no trae el flag");
        assertEquals("true", pool.getDataSourceProperties().getProperty("useAffectedRows"));
        assertDoesNotThrow(() -> new MysqlConnectionGuard(dataSource).afterPropertiesSet());
    }

    @Test
    @DisplayName("Las fechas que pone la base quedan en UTC")
    void sessionTimeZoneIsUtc() {
        Long offset = jdbcTemplate.queryForObject(
                "SELECT TIMESTAMPDIFF(SECOND, UTC_TIMESTAMP(), NOW())", Long.class);

        assertEquals(0L, offset);
    }

    @Test
    @DisplayName("Sin useAffectedRows el arranque se frena")
    void startupFailsWhenDuplicatesWouldReportOne() {
        MysqlConnectionGuard guard = new MysqlConnectionGuard(
                rawDataSource("connectionTimeZone=UTC&forceConnectionTimeZoneToSession=true"));

        IllegalStateException error = assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
        assertTrue(error.getMessage().contains("useAffectedRows"));
    }

    @Test
    @DisplayName("Con la sesion fuera de UTC el arranque se frena")
    void startupFailsWhenTheSessionIsNotUtc() {
        MysqlConnectionGuard guard = new MysqlConnectionGuard(rawDataSource(
                "useAffectedRows=true&connectionTimeZone=-03:00&forceConnectionTimeZoneToSession=true"));

        IllegalStateException error = assertThrows(IllegalStateException.class, guard::afterPropertiesSet);
        assertTrue(error.getMessage().contains("UTC"));
    }

    @Test
    @DisplayName("La prueba de arranque no deja filas ni en processed_events ni en su auditoria")
    void probeLeavesNoRows() throws Exception {
        // Se compara con el antes: otros tests de la misma base registran eventos globales de verdad.
        String[] tables = {"processed_events", "processed_events_audit"};
        int[] before = new int[tables.length];
        for (int i = 0; i < tables.length; i++) {
            before[i] = globalRows(tables[i]);
        }

        new MysqlConnectionGuard(dataSource).afterPropertiesSet();

        for (int i = 0; i < tables.length; i++) {
            assertEquals(before[i], globalRows(tables[i]), tables[i]);
        }
    }

    private int globalRows(String table) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM " + table + " WHERE event_type = 'GLOBAL_CONFIGURATION_CHANGED'", Integer.class);
    }
}
