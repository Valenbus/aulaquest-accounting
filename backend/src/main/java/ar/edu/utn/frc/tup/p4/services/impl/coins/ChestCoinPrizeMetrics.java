package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Locale;

/**
 * Chest coins prize metrics (#419), exposed at /actuator/prometheus. Name
 * accounting.coins.chest.coin.prize and low-cardinality tags (platform convention):
 * never an account, student, order or event id. A repeated event_id is not counted here:
 * accounting.messaging.inbound.duplicate already counts it.
 */
@SuppressWarnings("PMD.CommentSize") // one line per series
public class ChestCoinPrizeMetrics {

    /** Chest coins prizes by result and reason. */
    public static final String CHEST_COIN_PRIZE = "accounting.coins.chest.coin.prize";

    /** Value of the reason tag when the result has no rejection reason. */
    public static final String NO_REASON = "none";

    /** How one prize ended. */
    public enum Result {
        /** The prize was credited. */
        APPLIED,
        /** The order already had its prize: nothing written. */
        ALREADY_APPLIED,
        /** A business rule refused it and the message went to the DLT. */
        REJECTED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every real series at 0: without it increase() does not see
     * the first event of each pod (the step from "does not exist" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public ChestCoinPrizeMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        counter(Result.APPLIED, NO_REASON);
        counter(Result.ALREADY_APPLIED, NO_REASON);
        for (ChestCoinPrizeRejectionReason reason : ChestCoinPrizeRejectionReason.values()) {
            counter(Result.REJECTED, tagOf(reason));
        }
    }

    /** Counts a prize whose transaction already committed. */
    public void applied() {
        counter(Result.APPLIED, NO_REASON).increment();
    }

    /** Counts an order that already had its prize. */
    public void alreadyApplied() {
        counter(Result.ALREADY_APPLIED, NO_REASON).increment();
    }

    /**
     * Counts a refused prize.
     * @param reason why the business rule refused it
     */
    public void rejected(ChestCoinPrizeRejectionReason reason) {
        counter(Result.REJECTED, tagOf(reason)).increment();
    }

    private static String tagOf(ChestCoinPrizeRejectionReason reason) {
        return reason.name().toLowerCase(Locale.ROOT);
    }

    private Counter counter(Result result, String reason) {
        return Counter.builder(CHEST_COIN_PRIZE)
                .description("Chest coins prizes by result and reason")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .tag("reason", reason)
                .register(registry);
    }
}
