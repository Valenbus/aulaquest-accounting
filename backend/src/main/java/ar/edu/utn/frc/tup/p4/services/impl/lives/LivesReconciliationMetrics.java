package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesReconciliationStatus;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicLong;
import org.springframework.stereotype.Component;

/**
 * Metricas de la conciliacion de vidas, en /actuator/prometheus. Nombres
 * accounting.lives.reconciliation.* y tags de pocos valores (S5): nunca una
 * cuenta ni un alumno. Mismo esquema que CoinsReconciliationMetrics, mas el
 * contador de descuadres, que suma en cada alerta: del job y del ADMIN.
 */
@Component
public class LivesReconciliationMetrics {

    /** Corridas del job por resultado. */
    public static final String RUNS = "accounting.lives.reconciliation.runs";

    /** Cuentas que recorrio el job, por resultado. */
    public static final String ACCOUNTS = "accounting.lives.reconciliation.accounts";

    /** Cada linea LIVES_RECONCILIATION_*: cuenta que no cuadra o no se pudo ver. */
    public static final String DISCREPANCIES = "accounting.lives.reconciliation.discrepancies";

    /** Duracion de cada corrida completa del job. */
    public static final String DURATION = "accounting.lives.reconciliation.duration";

    /** Segundos epoch del final de la ultima corrida, termine como termine. */
    public static final String LAST_RUN = "accounting.lives.reconciliation.last.run";

    /** Como termino una corrida del job. */
    public enum RunResult {
        /** Recorrio todas las cuentas. */
        COMPLETED,
        /** Se corto con una excepcion. */
        FAILED
    }

    /** Registro de Micrometer de la aplicacion. */
    private final MeterRegistry registry;

    /** Valor del gauge: segundos epoch de la ultima corrida, 0 si no hubo. */
    private final AtomicLong lastRunEpochSeconds = new AtomicLong();

    /**
     * Registra el gauge y todos los contadores en 0: sin la serie, increase()
     * no ve el primer evento de cada pod (el paso de "no existe" a 1).
     * @param meterRegistry registro de Micrometer de la aplicacion
     */
    public LivesReconciliationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        Gauge.builder(LAST_RUN, lastRunEpochSeconds, AtomicLong::get)
                .description("Epoch seconds when the last lives reconciliation run finished; 0 if none")
                .baseUnit("seconds")
                .register(registry);
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
        for (LivesReconciliationStatus status : LivesReconciliationStatus.values()) {
            accountsCounter(status);
            if (status != LivesReconciliationStatus.CONSISTENT) {
                discrepancyCounter(status);
            }
        }
    }

    /**
     * Cuenta una alerta de la conciliacion: la misma cuenta que deja su linea
     * LIVES_RECONCILIATION_*. Solo diagnostica: no corrige nada.
     * @param status DISCREPANCY o INCONCLUSIVE
     */
    public void alert(LivesReconciliationStatus status) {
        if (status == LivesReconciliationStatus.CONSISTENT) {
            throw new IllegalArgumentException("A consistent account is not an alert");
        }
        discrepancyCounter(status).increment();
    }

    /**
     * Registra una corrida que recorrio todas las cuentas.
     * @param summary resultado de la corrida
     */
    public void runCompleted(LivesReconciliationRunSummary summary) {
        runCounter(RunResult.COMPLETED).increment();
        accountsCounter(LivesReconciliationStatus.CONSISTENT).increment(summary.consistentAccounts());
        accountsCounter(LivesReconciliationStatus.DISCREPANCY).increment(summary.discrepancyAccounts());
        accountsCounter(LivesReconciliationStatus.INCONCLUSIVE).increment(summary.inconclusiveAccounts());
        Timer.builder(DURATION)
                .description("Duration of a completed lives reconciliation run")
                .register(registry)
                .record(Duration.between(summary.startedAt(), summary.finishedAt()));
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    /** Registra una corrida que se corto con una excepcion. */
    public void runFailed() {
        runCounter(RunResult.FAILED).increment();
        lastRunEpochSeconds.set(Instant.now().getEpochSecond());
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(RUNS)
                .description("Lives reconciliation runs by result")
                .tag("result", tag(result))
                .register(registry);
    }

    private Counter accountsCounter(LivesReconciliationStatus status) {
        return Counter.builder(ACCOUNTS)
                .description("Accounts visited by the lives reconciliation job by result")
                .tag("result", tag(status))
                .register(registry);
    }

    private Counter discrepancyCounter(LivesReconciliationStatus status) {
        return Counter.builder(DISCREPANCIES)
                .description("Accounts whose lives do not match the ledger or could not be checked")
                .tag("result", tag(status))
                .register(registry);
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
