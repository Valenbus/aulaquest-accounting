package ar.edu.utn.frc.tup.archfixtures.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;

/** La clase Metrics de un dominio: el unico lugar que registra sus metricas. */
public class FixtureWalletMetrics {

    private final Counter credits;

    public FixtureWalletMetrics(MeterRegistry registry) {
        this.credits = Counter.builder("accounting.wallet.credit").register(registry);
    }

    public void credited() {
        credits.increment();
    }
}
