package ar.edu.utn.frc.tup.p4.configs;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.atomic.AtomicInteger;

// Revision de #544: perder el lock de instancia solo dejaba un CRITICAL en el
// log. Con el gauge, el dashboard y una alerta ven que la instancia no lo tiene
// (0) o que lo tienen dos a la vez (la suma entre instancias pasa de 1). No
// cambia el health: perder el lock no impide atender HTTP (health.md).
/**
 * Whether this instance holds the instance lock (SCALE-06).
 */
public final class InstanceLockMetrics {

    /** 1 while this instance holds the instance lock, 0 otherwise. */
    public static final String HELD = "accounting.instance.lock.held";

    /** Last known state, read by the gauge. */
    private final AtomicInteger held = new AtomicInteger();

    /**
     * Registers the gauge at 0: the lock is taken after the registry exists.
     * @param registry Micrometer registry of the application
     */
    public InstanceLockMetrics(MeterRegistry registry) {
        Gauge.builder(HELD, held, AtomicInteger::get)
                .description("1 while this instance holds the instance lock of accounting-service, 0 otherwise")
                .register(registry);
    }

    /**
     * Records whether this instance holds the lock.
     * @param holds true while it holds it
     */
    public void record(boolean holds) {
        held.set(holds ? 1 : 0);
    }
}
