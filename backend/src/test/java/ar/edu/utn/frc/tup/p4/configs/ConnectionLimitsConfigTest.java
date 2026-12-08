package ar.edu.utn.frc.tup.p4.configs;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Limites de carga (plan de resiliencia, 6.5): los hilos de Tomcat se dimensionan
 * contra el pool de MySQL y nadie espera una conexion mas de unos segundos.
 */
class ConnectionLimitsConfigTest {

    /** Mas de esto esperando una conexion y el pedido ya lo corto el Gateway. */
    private static final int MAX_POOL_WAIT_MILLIS = 5000;

    /** Lo minimo que le queda a HTTP cuando todo lo demas tiene su conexion (SCALE-03, #528). */
    private static final int MIN_HTTP_RESERVE = 10;

    /** El relay: la sesion de su lock, la de su tanda y el intento del disparador (OutboxRelayTrigger). */
    private static final int RELAY_CONNECTIONS = 3;

    /** Un valor con variable de entorno, ${VARIABLE:default}: vale el default. */
    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{[^:}]+:([^}]+)}");

    @Test
    void tomcatHasMoreThreadsThanConnectionsButNotTheDefault200() throws IOException {
        Properties base = load("application.properties");

        int threads = Integer.parseInt(base.getProperty("server.tomcat.threads.max"));
        int pool = Integer.parseInt(base.getProperty("spring.datasource.hikari.maximum-pool-size"));

        assertTrue(threads > pool, "threads " + threads + " vs pool " + pool);
        assertTrue(threads < 200, "threads " + threads);
        assertNotNull(base.getProperty("server.tomcat.accept-count"));
    }

    /**
     * En Tomcat, connection-timeout tambien es el keep-alive si no se fija otro: bajarlo
     * cortaria las conexiones que el Gateway reutiliza. Queda en el default.
     */
    @Test
    void theKeepAliveOfTheGatewayConnectionsIsNotShortened() throws IOException {
        assertNull(load("application.properties").getProperty("server.tomcat.connection-timeout"));
    }

    @Test
    void nobodyWaitsLongForAConnection() throws IOException {
        for (String name : new String[] {"application.properties", "application-prod.properties"}) {
            int wait = Integer.parseInt(load(name).getProperty("spring.datasource.hikari.connection-timeout"));

            assertTrue(wait <= MAX_POOL_WAIT_MILLIS, name + ": " + wait);
        }
    }

    @Test
    void prodUsesTheSamePoolAsTheBase() throws IOException {
        Properties base = load("application.properties");
        Properties prod = load("application-prod.properties");

        for (String key : new String[] {"spring.datasource.hikari.maximum-pool-size",
                "spring.datasource.hikari.connection-timeout"}) {
            assertEquals(base.getProperty(key), prod.getProperty(key), key);
        }
    }

    /**
     * SCALE-03 (#528): el pool es una suma. Cada hilo que no atiende HTTP (los consumidores de
     * Kafka, el relay, el scheduler y el archivado) puede tener una conexion a la vez, y lo que
     * sobra es de HTTP. Un hilo nuevo sin agrandar el pool hace fallar este test. Cuenta los
     * valores del archivo: una variable de entorno que sube un hilo en un despliegue no se ve.
     */
    @Test
    void httpKeepsItsReserveWhenEveryOtherThreadHoldsAConnection() throws IOException {
        Properties base = load("application.properties");

        // Si falta la propiedad, el default de la anotacion del listener.
        int kafka = intValue(base, "accounting.messaging.inbound-concurrency", 3)
                + intValue(base, "accounting.messaging.challenges-concurrency", 3)
                + intValue(base, "accounting.messaging.market-concurrency", 3)
                + intValue(base, "accounting.messaging.courses-concurrency", 1);
        int scheduler = intValue(base, "spring.task.scheduling.pool.size", 1);
        int archive = new AccountArchiveExecutionConfiguration().accountArchiveExecutor().getMaxPoolSize();
        int pool = intValue(base, "spring.datasource.hikari.maximum-pool-size", 0);

        int reserve = pool - kafka - RELAY_CONNECTIONS - scheduler - archive;

        assertTrue(reserve >= MIN_HTTP_RESERVE, "pool " + pool + " leaves " + reserve + " for HTTP (kafka "
                + kafka + ", relay " + RELAY_CONNECTIONS + ", scheduler " + scheduler + ", archive " + archive + ")");
        // SCALE-04: las lecturas de docentes y ADMIN son parte de HTTP y nunca se llevan toda la reserva.
        int analytics = intValue(base, "app.analytics.max-concurrent", 0);
        assertTrue(analytics >= 1 && reserve - analytics >= MIN_HTTP_RESERVE / 2, "analytic reads " + analytics
                + " of an HTTP reserve of " + reserve);
    }

    private static int intValue(Properties properties, String key, int fallback) {
        String value = properties.getProperty(key);
        if (value == null) {
            return fallback;
        }
        Matcher placeholder = PLACEHOLDER.matcher(value.trim());
        return Integer.parseInt(placeholder.matches() ? placeholder.group(1).trim() : value.trim());
    }

    /** Lee el archivo de main: en el classpath de test, application.properties es el de test. */
    private static Properties load(String name) throws IOException {
        Properties properties = new Properties();
        try (InputStream in = Files.newInputStream(Path.of("src/main/resources", name))) {
            properties.load(in);
        }
        return properties;
    }
}
