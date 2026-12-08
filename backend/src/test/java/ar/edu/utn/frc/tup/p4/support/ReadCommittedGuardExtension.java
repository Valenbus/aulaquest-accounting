package ar.edu.utn.frc.tup.p4.support;

import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.BeforeEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;

/**
 * Falla el test durante el que un flujo de produccion bloqueo fuera de READ
 * COMMITTED (#579). Se registra solo, por META-INF/services, para todos los tests.
 */
public class ReadCommittedGuardExtension implements BeforeEachCallback, AfterEachCallback {

    private static final AtomicInteger RUNS = new AtomicInteger();

    /** Cuantas veces corrio, para que un test pruebe que esta conectada. */
    public static int runs() {
        return RUNS.get();
    }

    @Override
    public void beforeEach(ExtensionContext context) {
        RUNS.incrementAndGet();
        ReadCommittedStatementInspector.drain();
    }

    @Override
    public void afterEach(ExtensionContext context) {
        Set<String> found = new TreeSet<>(ReadCommittedStatementInspector.drain());
        if (!found.isEmpty()) {
            throw new AssertionError("A flow locked outside READ_COMMITTED: set isolation = "
                    + "Isolation.READ_COMMITTED on its transaction, or add it to the EXCEPTIONS of "
                    + "ReadCommittedStatementInspector with a reason: " + found);
        }
    }
}
