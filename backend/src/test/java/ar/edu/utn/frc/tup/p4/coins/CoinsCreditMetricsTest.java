package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names and tags are the Grafana contract: change them on purpose. */
class CoinsCreditMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinsCreditMetrics metrics = new CoinsCreditMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    @DisplayName("the counter is named accounting.coins.credit with only the result tag")
    void nameAndTags() {
        metrics.rejected();

        assertEquals("accounting.coins.credit", CoinsCreditMetrics.CREDIT);
        assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).tag("result", "rejected").counter().count());
        registry.get(CoinsCreditMetrics.CREDIT).counters().forEach(counter ->
                assertEquals(1, counter.getId().getTags().size()));
    }

    @Test
    @DisplayName("every series is born at 0, one per result")
    void seriesAreBornAtZero() {
        assertEquals(CoinsCreditMetrics.Result.values().length,
                registry.get(CoinsCreditMetrics.CREDIT).counters().size());
        for (CoinsCreditMetrics.Result result : CoinsCreditMetrics.Result.values()) {
            assertEquals(0, count(result.name().toLowerCase(Locale.ROOT)));
        }
    }

    @Test
    @DisplayName("tag values are lower case, match the enum and carry no id")
    void tagValuesAreLowerCaseAndHaveNoIds() {
        Set<String> expected = Arrays.stream(CoinsCreditMetrics.Result.values())
                .map(result -> result.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());
        Set<String> actual = registry.get(CoinsCreditMetrics.CREDIT).counters().stream()
                .map(counter -> counter.getId().getTag("result"))
                .collect(Collectors.toSet());

        assertEquals(expected, actual);
        actual.forEach(value -> assertTrue(value.matches("[a-z_]+"), value));
    }

    @Test
    @DisplayName("counting after the zero adds one and creates no new series")
    void countingAddsOneAndNoNewSeries() {
        int before = registry.get(CoinsCreditMetrics.CREDIT).counters().size();

        metrics.rejected();
        metrics.alreadySettled();
        metrics.credited();

        assertEquals(1, count("rejected"));
        assertEquals(1, count("already_settled"));
        assertEquals(1, count("credited"));
        assertEquals(before, registry.get(CoinsCreditMetrics.CREDIT).counters().size());
    }

    private double count(String result) {
        return registry.get(CoinsCreditMetrics.CREDIT).tag("result", result).counter().count();
    }

    @Test
    @DisplayName("a duplicate of a settled attempt counts right away as already_settled")
    void alreadySettled() {
        metrics.alreadySettled();

        assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).tag("result", "already_settled")
                .counter().count());
        assertEquals(0, count("credited"));
    }

    @Test
    @DisplayName("without a transaction a credit counts right away")
    void creditedWithoutTransaction() {
        metrics.credited();

        assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).tag("result", "credited").counter().count());
    }

    @Test
    @DisplayName("inside a transaction a credit counts only after the commit")
    void creditedWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.credited();

        assertEquals(0, count("credited"));
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        synchronizations.forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, registry.get(CoinsCreditMetrics.CREDIT).tag("result", "credited").counter().count());
    }

    @Test
    @DisplayName("inside a transaction that rolls back a credit is never counted")
    void creditedIsLostOnRollback() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.credited();
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, count("credited"));
    }
}
