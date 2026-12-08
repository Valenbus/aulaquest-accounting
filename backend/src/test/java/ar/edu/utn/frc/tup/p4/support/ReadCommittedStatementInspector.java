package ar.edu.utn.frc.tup.p4.support;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Anota cada SELECT ... FOR UPDATE que corre en una transaccion de produccion que
 * no es READ COMMITTED (#579, TEST-04). Lo cubre todo lo que los tests ejercitan,
 * tambien lo que abre un TransactionTemplate. ReadCommittedGuardExtension hace
 * fallar al test que dejo anotaciones. Una transaccion que abre un test no cuenta.
 * Limite: no ve un FOR SHARE (JpaRevokedOrderRepository.isRevoked).
 */
public class ReadCommittedStatementInspector implements StatementInspector {

    /** Propiedad de Hibernate que prende el inspector. */
    public static final String HIBERNATE_PROPERTY = "hibernate.session_factory.statement_inspector";

    /** Puntos de entrada que se dejan fuera del control, con el motivo. */
    static final Map<String, String> EXCEPTIONS = Map.of();

    /** Propiedades JPA de los tests de H2 que arman su propio EntityManagerFactory. */
    public static Map<String, Object> h2JpaProperties() {
        return Map.of("hibernate.hbm2ddl.auto", "validate", "hibernate.show_sql", "false",
                HIBERNATE_PROPERTY, ReadCommittedStatementInspector.class.getName());
    }

    private static final Set<String> VIOLATIONS = ConcurrentHashMap.newKeySet();

    @Override
    public String inspect(String sql) {
        if (sql != null && sql.toLowerCase(Locale.ROOT).contains(" for update")
                && TransactionSynchronizationManager.isActualTransactionActive()) {
            Integer isolation = TransactionSynchronizationManager.getCurrentTransactionIsolationLevel();
            if (isolation == null || isolation != TransactionDefinition.ISOLATION_READ_COMMITTED) {
                String opener = opener();
                if (opener != null && EXCEPTIONS.keySet().stream().noneMatch(opener::startsWith)) {
                    VIOLATIONS.add(opener + " (isolation " + (isolation == null ? "DEFAULT" : isolation) + ")");
                }
            }
        }
        return sql;
    }

    /** Quien abrio la transaccion, o null si fue un test. */
    private static String opener() {
        String name = TransactionSynchronizationManager.getCurrentTransactionName();
        if (name != null) {
            int dot = name.lastIndexOf('.');
            return dot > 0 && isTestClass(name.substring(0, dot)) ? null : name;
        }
        List<StackWalker.StackFrame> frames = StackWalker.getInstance().walk(
                stream -> stream.collect(Collectors.toList()));
        int outermost = -1;
        for (int i = 0; i < frames.size(); i++) {
            StackWalker.StackFrame frame = frames.get(i);
            if (frame.getClassName().endsWith(".TransactionTemplate") && frame.getMethodName().startsWith("execute")) {
                outermost = i;
            }
        }
        for (int i = outermost + 1; outermost >= 0 && i < frames.size(); i++) {
            String caller = frames.get(i).getClassName();
            if (!caller.startsWith("org.springframework.") && !caller.contains("$$")) {
                return isTestClass(caller) ? null : caller + " (TransactionTemplate)";
            }
        }
        return "unnamed transaction";
    }

    private static boolean isTestClass(String className) {
        try {
            Class<?> type = Class.forName(className, false, ReadCommittedStatementInspector.class.getClassLoader());
            return type.getProtectionDomain().getCodeSource().getLocation().toString().contains("test-classes");
        } catch (ReflectiveOperationException | LinkageError | NullPointerException e) {
            return false;
        }
    }

    /** Las anotaciones hechas desde la ultima vez, que se vacian al leerlas. */
    public static Set<String> drain() {
        Set<String> found = Set.copyOf(VIOLATIONS);
        VIOLATIONS.removeAll(found);
        return found;
    }
}
