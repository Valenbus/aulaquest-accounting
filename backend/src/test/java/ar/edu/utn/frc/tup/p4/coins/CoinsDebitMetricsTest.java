package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names and tags are the Grafana contract: change them on purpose. */
class CoinsDebitMetricsTest {

    private static final CoinDebitType PURCHASE = CoinDebitType.DIRECT_PURCHASE_DEBIT;

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinsDebitMetrics metrics = new CoinsDebitMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    private double count(String result, String movementType) {
        Counter counter = registry.get(CoinsDebitMetrics.DEBIT).tag("result", result)
                .tag("movement_type", movementType).counter();
        return counter.count();
    }

    @Test
    @DisplayName("the counter is named accounting.coins.debit with only result and movement_type")
    void nameAndTags() {
        metrics.rejected(PURCHASE);

        assertEquals("accounting.coins.debit", CoinsDebitMetrics.DEBIT);
        assertEquals(1, count("rejected", "direct_purchase_debit"));
        Set<String> keys = registry.get(CoinsDebitMetrics.DEBIT).counters().stream()
                .flatMap(counter -> counter.getId().getTags().stream())
                .map(Tag::getKey).collect(Collectors.toSet());
        assertEquals(Set.of("result", "movement_type"), keys);
    }

    @Test
    @DisplayName("the ten series exist at 0 as soon as the metrics are built")
    void seriesAreBornAtZero() {
        assertEquals(10, registry.get(CoinsDebitMetrics.DEBIT).counters().size());
        for (String result : List.of("debited", "rejected")) {
            for (String type : List.of("direct_purchase_debit", "auction_win_debit",
                    "auction_losing_bid_debit", "collective_purchase_debit", "collective_forfeit_debit")) {
                assertEquals(0, count(result, type));
            }
        }
    }

    @Test
    @DisplayName("tag values are lower case and carry no id")
    void tagValuesAreLowerCaseAndHaveNoIds() {
        registry.get(CoinsDebitMetrics.DEBIT).counters().forEach(counter ->
                counter.getId().getTags().forEach(tag ->
                        assertTrue(tag.getValue().matches("[a-z_]+"), tag.getValue())));
    }

    @Test
    @DisplayName("without a transaction a debit counts right away")
    void debitedWithoutTransaction() {
        metrics.debited(PURCHASE);

        assertEquals(1, count("debited", "direct_purchase_debit"));
        assertEquals(0, count("debited", "auction_win_debit"));
    }

    @Test
    @DisplayName("each debit type counts in its own series")
    void debitedByType() {
        metrics.debited(CoinDebitType.AUCTION_WIN_DEBIT);

        assertEquals(1, count("debited", "auction_win_debit"));
        assertEquals(0, count("debited", "direct_purchase_debit"));
    }

    @Test
    @DisplayName("inside a transaction a debit counts only after the commit")
    void debitedWaitsForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.debited(PURCHASE);

        assertEquals(0, count("debited", "direct_purchase_debit"));
        TransactionSynchronizationManager.getSynchronizations()
                .forEach(TransactionSynchronization::afterCommit);
        assertEquals(1, count("debited", "direct_purchase_debit"));
    }

    @Test
    @DisplayName("inside a transaction that rolls back a debit is never counted")
    void debitedIsLostOnRollback() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.debited(PURCHASE);
        TransactionSynchronizationManager.getSynchronizations().forEach(sync ->
                sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, count("debited", "direct_purchase_debit"));
    }

    @Test
    @DisplayName("a rejected debit counts right away, even inside a transaction")
    void rejectedCountsRightAway() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.rejected(PURCHASE);

        assertEquals(1, count("rejected", "direct_purchase_debit"));
        assertEquals(0, count("debited", "direct_purchase_debit"));
    }
}
