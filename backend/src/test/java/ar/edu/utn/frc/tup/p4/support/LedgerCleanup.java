package ar.edu.utn.frc.tup.p4.support;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;

/**
 * Borra filas de coins_ledgers o lives_ledgers al limpiar un test de integracion.
 *
 * <p>Los dos ledgers son append-only tambien en la base: su trigger BEFORE DELETE rechaza el
 * borrado salvo que la conexion haya prendido {@value #CLEANUP_VARIABLE} = 1
 * (V20261117184244__ledgers_db_immutability.sql). Este helper la prende, corre el borrado en esa
 * misma conexion y la vuelve a NULL antes de devolverla al pool, aunque el borrado falle: si
 * quedara prendida, el test siguiente que tome esa conexion borraria sin control.</p>
 *
 * <p>Si el reset falla despues de un borrado fallido, se suma como suprimida y sale la causa del
 * borrado. Si falla despues de un borrado exitoso, la excepcion del reset sale sola: el test cae
 * en vez de devolver al pool una conexion con la variable prendida sin avisar.</p>
 *
 * <p>Solo para tests. El codigo de src/main nunca borra un asiento ni nombra la variable
 * (LedgerCleanupVariableTest). Un UPDATE de un ledger no tiene excepcion, ni aca.</p>
 *
 * <p>Limite conocido: el trigger compara la variable como numero, asi que un texto como '1x' o
 * '1.0' tambien habilita el borrado. Solo este helper la prende, y siempre con 1. La migracion ya
 * esta en develop y no se edita: endurecerlo pediria una migracion nueva que recree los triggers.</p>
 */
public final class LedgerCleanup {

    /** Variable de sesion de MySQL que habilita el borrado de los ledgers. */
    public static final String CLEANUP_VARIABLE = "@accounting_ledger_cleanup";

    private LedgerCleanup() {
    }

    /**
     * Corre un DELETE sobre un ledger con el borrado habilitado solo para esa sentencia.
     * @param jdbc template del test
     * @param sql sentencia DELETE con parametros posicionales
     * @param args valores de los parametros, en orden
     * @return filas borradas
     */
    @SuppressWarnings("PMD.AvoidCatchingThrowable") // rethrown unchanged after resetting the variable
    public static int delete(JdbcTemplate jdbc, String sql, Object... args) {
        Integer deleted = jdbc.execute((ConnectionCallback<Integer>) connection -> {
            setCleanup(connection, "1");
            int rows;
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                for (int index = 0; index < args.length; index++) {
                    statement.setObject(index + 1, args[index]);
                }
                rows = statement.executeUpdate();
            } catch (Throwable failure) { // also an Error: the variable must never stay on
                resetAfter(connection, failure);
                throw failure;
            }
            setCleanup(connection, "NULL");
            return rows;
        });
        return deleted == null ? 0 : deleted;
    }

    /**
     * Vuelve la variable a NULL despues de un borrado fallido sin tapar su causa.
     * Si el reset tambien falla, queda como suprimida de la falla original.
     */
    private static void resetAfter(Connection connection, Throwable failure) {
        try {
            setCleanup(connection, "NULL");
        } catch (SQLException resetFailure) {
            failure.addSuppressed(resetFailure);
        }
    }

    /**
     * Borra todos los asientos de una cuenta en un ledger: primero las reversiones, porque
     * reversion_of_id apunta a la misma tabla.
     * @param jdbc template del test
     * @param table coins_ledgers o lives_ledgers
     * @param accountId cuenta cuyos asientos se borran
     */
    public static void deleteAccountEntries(JdbcTemplate jdbc, String table, String accountId) {
        if (!"coins_ledgers".equals(table) && !"lives_ledgers".equals(table)) {
            throw new IllegalArgumentException("Not a ledger: " + table);
        }
        delete(jdbc, "DELETE FROM " + table + " WHERE account_id = ? AND reversion_of_id IS NOT NULL", accountId);
        delete(jdbc, "DELETE FROM " + table + " WHERE account_id = ?", accountId);
    }

    private static void setCleanup(Connection connection, String value) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SET " + CLEANUP_VARIABLE + " = " + value);
        }
    }
}
