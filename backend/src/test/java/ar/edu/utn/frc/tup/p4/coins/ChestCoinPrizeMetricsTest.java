package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestCoinPrizeMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * accounting.coins.chest.coin.prize (#419): every real series exists at 0 and each prize counts
 * once, with only the result and the reason as tags.
 */
class ChestCoinPrizeMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ChestCoinPrizeMetrics metrics = new ChestCoinPrizeMetrics(registry);

    @Test
    @DisplayName("registra en 0 las series de cada resultado y de cada motivo de rechazo")
    void registersEverySeriesAtZero() {
        assertEquals(2 + ChestCoinPrizeRejectionReason.values().length,
                registry.find(ChestCoinPrizeMetrics.CHEST_COIN_PRIZE).counters().size());
        assertEquals(0.0, count("applied", "none"));
        assertEquals(0.0, count("rejected", "account_inactive"));
    }

    @Test
    @DisplayName("cuenta cada premio en su serie")
    void countsEachPrizeInItsSeries() {
        metrics.applied();
        metrics.alreadyApplied();
        metrics.rejected(ChestCoinPrizeRejectionReason.PURCHASE_NOT_FOUND);

        assertEquals(1.0, count("applied", "none"));
        assertEquals(1.0, count("already_applied", "none"));
        assertEquals(1.0, count("rejected", "purchase_not_found"));
        assertEquals(0.0, count("rejected", "account_not_found"));
    }

    private double count(String result, String reason) {
        return registry.get(ChestCoinPrizeMetrics.CHEST_COIN_PRIZE).tag("result", result).tag("reason", reason)
                .counter().count();
    }
}
