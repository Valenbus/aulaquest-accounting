package ar.edu.utn.frc.tup.p4.services.impl.coins;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Challenge credit metrics, exposed at /actuator/prometheus. Name
 * accounting.coins.credit and a low-cardinality tag (platform convention):
 * never an account, student, event or challenge id.
 */
@Component
public class CoinsCreditMetrics {

    /** Challenge credits by result. */
    public static final String CREDIT = "accounting.coins.credit";

    /** How one challenge credit ended. */
    public enum Result {
        /** The credit was committed. */
        CREDITED,
        /** The awarded amount was zero, negative or missing. */
        REJECTED,
        /** The attempt had already credited this account. */
        ALREADY_SETTLED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every series at 0: without it increase() does not see the
     * first event of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinsCreditMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (Result result : Result.values()) {
            counter(result);
        }
    }

    /**
     * Counts a credit once its transaction commits. The credit runs inside
     * the liquidation transaction: if a later step fails, everything rolls
     * back and the message is retried, so counting right away would add a
     * credit that never existed for each retry. Without a transaction there
     * is nothing to wait for and it counts right away.
     */
    public void credited() {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            count(Result.CREDITED);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        count(Result.CREDITED);
                    }
                });
    }

    /** Counts a credit refused for its amount. It is not retried: counts now. */
    public void rejected() {
        count(Result.REJECTED);
    }

    /** Counts a duplicate of a settled attempt. It is not retried: now. */
    public void alreadySettled() {
        count(Result.ALREADY_SETTLED);
    }

    private void count(Result result) {
        counter(result).increment();
    }

    private Counter counter(Result result) {
        return Counter.builder(CREDIT)
                .description("Challenge coin credits by result")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
