package ar.edu.utn.frc.tup.p4.support;

import com.zaxxer.hikari.HikariDataSource;
import java.lang.reflect.Field;
import java.sql.SQLException;
import javax.sql.DataSource;

/**
 * Cambia el timeout de conexion de un pool de Hikari que ya esta corriendo, para los tests que lo agotan.
 *
 * <p>El MXBean solo cambia la configuracion: el pool copia el valor recien en su housekeeping, cada 30 s.
 * Hasta entonces, el primer pedido con el pool agotado espera el timeout anterior (30 s por defecto),
 * aunque el test lo haya bajado. Por eso se escribe tambien en el pool, que es lo mismo que haria el
 * housekeeping. Si Hikari cambia el campo, falla con un error claro en vez de volver a esperar de mas.</p>
 */
public final class HikariPoolTimeout {

    private HikariPoolTimeout() {
    }

    /**
     * Aplica el timeout ya mismo, en la configuracion y en el pool.
     * Busca el campo del pool antes de tocar la configuracion: si Hikari lo cambio, falla sin dejar el
     * timeout bajo en un contexto que reusan otras clases.
     * @param dataSource el datasource del contexto, un pool de Hikari
     * @param millis el timeout de conexion (Hikari no acepta menos de 250 ms)
     * @return el timeout que tenia antes, para restaurarlo
     * @throws SQLException si el datasource no es de Hikari
     */
    public static long apply(DataSource dataSource, long millis) throws SQLException {
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        Object pool = hikari.getHikariPoolMXBean();
        Field timeout;
        try {
            timeout = field(pool.getClass(), "connectionTimeout");
            timeout.setAccessible(true);
        } catch (NoSuchFieldException changed) {
            throw new IllegalStateException("Hikari ya no guarda el timeout en el campo connectionTimeout del pool",
                    changed);
        }
        long previous = hikari.getHikariConfigMXBean().getConnectionTimeout();
        hikari.getHikariConfigMXBean().setConnectionTimeout(millis);
        try {
            timeout.setLong(pool, hikari.getHikariConfigMXBean().getConnectionTimeout());
        } catch (IllegalAccessException denied) {
            hikari.getHikariConfigMXBean().setConnectionTimeout(previous);
            throw new IllegalStateException("No se pudo escribir el timeout en el pool de Hikari", denied);
        }
        return previous;
    }

    /** El campo vive en PoolBase, que no es publica: se busca subiendo desde la clase del pool. */
    private static Field field(Class<?> type, String name) throws NoSuchFieldException {
        for (Class<?> current = type; current != null; current = current.getSuperclass()) {
            try {
                return current.getDeclaredField(name);
            } catch (NoSuchFieldException notHere) {
                // sigue con la superclase
            }
        }
        throw new NoSuchFieldException(name);
    }
}
