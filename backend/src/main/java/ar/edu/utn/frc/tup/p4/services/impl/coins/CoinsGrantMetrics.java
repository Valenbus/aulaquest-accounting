package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.util.Locale;

/**
 * Metrics of coins moved by hand, exposed at /actuator/prometheus. Name accounting.coins.grant and
 * low-cardinality tags (platform convention): never a grant, student or account id. Called
 * after the transaction ended, so an operation that rolled back is never counted as applied.
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Component
public class CoinsGrantMetrics {

    /** Requests by result. */
    public static final String GRANT = "accounting.coins.grant";

    /** Value of the reason tag when nothing was refused. */
    private static final String NO_REASON = "none";

    /** How one request ended. */
    private enum Result {
        /** The operation was committed. */
        APPLIED,
        /** An earlier request had already run it. */
        REPLAYED,
        /** The whole operation was refused. */
        REJECTED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every series at 0: without it increase() does not see the first event of each pod.
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinsGrantMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (CoinGrantOperation operation : CoinGrantOperation.values()) {
            counter(Result.APPLIED, operation, NO_REASON);
            counter(Result.REPLAYED, operation, NO_REASON);
            for (CoinGrantRejection rejection : CoinGrantRejection.values()) {
                counter(Result.REJECTED, operation, lower(rejection));
            }
        }
    }

    /**
     * Counts a request that ended well.
     * @param operation CREDIT or DEBIT
     * @param replayed true when an earlier request had already run it
     */
    public void finished(CoinGrantOperation operation, boolean replayed) {
        counter(replayed ? Result.REPLAYED : Result.APPLIED, operation, NO_REASON).increment();
    }

    /**
     * Counts a refused request.
     * @param operation CREDIT or DEBIT
     * @param rejection why it was refused
     */
    public void rejected(CoinGrantOperation operation, CoinGrantRejection rejection) {
        counter(Result.REJECTED, operation, lower(rejection)).increment();
    }

    private static String lower(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }

    private Counter counter(Result result, CoinGrantOperation operation, String reason) {
        return Counter.builder(GRANT)
                .description("Coins moved by hand by result, action and reason")
                .tag("result", lower(result))
                .tag("action", lower(operation))
                .tag("reason", reason)
                .register(registry);
    }
}
