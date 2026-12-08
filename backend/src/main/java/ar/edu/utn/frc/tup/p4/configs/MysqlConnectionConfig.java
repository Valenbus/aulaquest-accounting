package ar.edu.utn.frc.tup.p4.configs;

import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Propiedades del driver que el servicio necesita en todos los perfiles.
 * Van en codigo y no en la URL: en prod la URL entera sale del entorno y el
 * application.properties de test tapa al de main. El detalle de cada una
 * esta en el mapa de abajo; MysqlConnectionGuard verifica que se apliquen.
 */
@Configuration
public class MysqlConnectionConfig {

    /** Prefijo de las URL JDBC de MySQL: a otros motores no se les toca nada. */
    static final String MYSQL_URL_PREFIX = "jdbc:mysql:";

    /**
     * useAffectedRows: sin el, un duplicado de registerIfAbsent da 1 y no 0.
     * connectionTimeZone y forceConnectionTimeZoneToSession: sesion en UTC,
     * asi NOW() y los DEFAULT CURRENT_TIMESTAMP guardan hora UTC.
     */
    static final Map<String, String> REQUIRED_PROPERTIES = Map.of(
            "useAffectedRows", "true",
            "connectionTimeZone", "UTC",
            "forceConnectionTimeZoneToSession", "true");

    // Sin estos timeouts, un pedido trabado sobre una cuenta espera el default
    // de InnoDB (50 s) con un hilo y una conexion tomados, y una conexion
    // colgada no se corta nunca. Despues del lock la transaccion se revierte
    // entera: 503 por HTTP, reintento por Kafka. socketTimeout (60 s) supera a
    // cualquier consulta del servicio. MysqlConnectionGuard no los verifica:
    // si la URL trae otro valor, gana la URL.
    /**
     * Timeouts (plan de resiliencia, 6.1): 5 s esperando un lock de fila,
     * 60 s esperando una respuesta y 3 s para abrir la conexion.
     */
    static final Map<String, String> TIMEOUT_PROPERTIES = Map.of(
            "sessionVariables", "innodb_lock_wait_timeout=5",
            "socketTimeout", "60000",
            "connectTimeout", "3000");

    /**
     * Agrega las propiedades al pool antes de que abra la primera conexion.
     * Si la URL trae un valor distinto, gana la URL y el guard lo frena.
     * @return el post procesador del pool de conexiones
     */
    @Bean
    public static BeanPostProcessor mysqlDriverPropertiesPostProcessor() {
        return new BeanPostProcessor() {
            @Override
            public Object postProcessBeforeInitialization(Object bean, String beanName) {
                if (bean instanceof HikariDataSource) {
                    addRequiredProperties((HikariDataSource) bean);
                }
                return bean;
            }
        };
    }

    private static void addRequiredProperties(HikariDataSource pool) {
        String url = pool.getJdbcUrl();
        if (url != null && url.startsWith(MYSQL_URL_PREFIX)) {
            REQUIRED_PROPERTIES.forEach(pool::addDataSourceProperty);
            TIMEOUT_PROPERTIES.forEach(pool::addDataSourceProperty);
        }
    }
}
