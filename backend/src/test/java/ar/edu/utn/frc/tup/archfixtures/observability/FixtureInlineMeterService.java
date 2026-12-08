package ar.edu.utn.frc.tup.archfixtures.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** Un servicio que registra su metrica en el medio de la logica. */
public class FixtureInlineMeterService {

    private final MeterRegistry registry;

    public FixtureInlineMeterService(MeterRegistry registry) {
        this.registry = registry;
    }

    public void credit() {
        Counter.builder("accounting.wallet.credit").register(registry).increment();
    }
}
