package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Purchase debit metrics, exposed at /actuator/prometheus. Name
 * accounting.coins.debit and two low-cardinality tags (platform convention):
 * never an account, student, order or hold id.
 */
@Component
public class CoinsDebitMetrics {

    /** Confirmed coin debits by result and movement type. */
    public static final String DEBIT = "accounting.coins.debit";

    /** How one debit ended. */
    public enum Result {
        /** The debit was committed in the ledger. */
        DEBITED,
        /** The debit left the balance negative and was refused. */
        REJECTED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every series at 0: without it increase() does not see the
     * first event of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinsDebitMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (Result result : Result.values()) {
            for (CoinDebitType type : CoinDebitType.values()) {
                counter(result, type);
            }
        }
    }

    /**
     * Counts a debit once its transaction commits. The debit runs inside
     * the confirmation transaction: if a later step fails, everything rolls
     * back and the command is retried, so counting right away would add a
     * debit that never existed. Without a transaction it counts right away.
     * @param type kind of debit that was written
     */
    public void debited(CoinDebitType type) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            count(Result.DEBITED, type);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(
                new TransactionSynchronization() {
                    @Override
                    public void afterCommit() {
                        count(Result.DEBITED, type);
                    }
                });
    }

    /**
     * Counts a debit refused for lack of balance. It is not retried: now.
     * @param type kind of debit that was refused
     */
    public void rejected(CoinDebitType type) {
        count(Result.REJECTED, type);
    }

    private void count(Result result, CoinDebitType type) {
        counter(result, type).increment();
    }

    private Counter counter(Result result, CoinDebitType type) {
        return Counter.builder(DEBIT)
                .description("Purchase coin debits by result and type")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .tag("movement_type",
                        type.toMovementType().name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
