package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReversalMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Names and tags are the Grafana contract: change them on purpose. */
class CoinsReversalMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinsReversalMetrics metrics = new CoinsReversalMetrics(registry);

    @Test
    @DisplayName("completed and resent carry reason=none")
    void completedAndResent() {
        metrics.completed();
        metrics.completed();
        metrics.resent();

        assertEquals("accounting.coins.reversal", CoinsReversalMetrics.REVERSAL);
        assertEquals(2, registry.get(CoinsReversalMetrics.REVERSAL).tag("result", "completed")
                .tag("reason", "none").counter().count());
        assertEquals(1, registry.get(CoinsReversalMetrics.REVERSAL).tag("result", "resent")
                .tag("reason", "none").counter().count());
    }

    @Test
    @DisplayName("a rejection carries its reason in lower case, one series per reason")
    void rejectedByReason() {
        metrics.rejected(CoinLedgerReversalRejectionReason.REVERSAL_BLOCKED_BY_PENDING_HOLDS);
        metrics.rejected(CoinLedgerReversalRejectionReason.REVERSAL_BLOCKED_BY_PENDING_HOLDS);
        metrics.rejected(CoinLedgerReversalRejectionReason.ALREADY_REVERSED);

        assertEquals(2, registry.get(CoinsReversalMetrics.REVERSAL).tag("result", "rejected")
                .tag("reason", "reversal_blocked_by_pending_holds").counter().count());
        assertEquals(1, registry.get(CoinsReversalMetrics.REVERSAL).tag("result", "rejected")
                .tag("reason", "already_reversed").counter().count());
    }

    @Test
    @DisplayName("the only tags are result and reason")
    void onlyTwoTags() {
        registry.get(CoinsReversalMetrics.REVERSAL).counters().forEach(counter ->
                assertEquals(2, counter.getId().getTags().size()));
    }

    @Test
    @DisplayName("every real series is born at 0: 2 with reason none and one per rejection reason")
    void seriesAreBornAtZero() {
        int reasons = CoinLedgerReversalRejectionReason.values().length;

        assertEquals(2 + reasons, registry.get(CoinsReversalMetrics.REVERSAL).counters().size());
        assertEquals(0, count("completed", "none"));
        assertEquals(0, count("resent", "none"));
        for (CoinLedgerReversalRejectionReason reason : CoinLedgerReversalRejectionReason.values()) {
            assertEquals(0, count("rejected", reason.name().toLowerCase(Locale.ROOT)));
        }
    }

    @Test
    @DisplayName("tag values are lower case and no impossible pair exists")
    void tagValuesAreLowerCaseAndHaveNoImpossiblePairs() {
        Set<String> rejectedReasons = Arrays.stream(CoinLedgerReversalRejectionReason.values())
                .map(reason -> reason.name().toLowerCase(Locale.ROOT))
                .collect(Collectors.toSet());

        registry.get(CoinsReversalMetrics.REVERSAL).counters().forEach(counter ->
                counter.getId().getTags().forEach(tag ->
                        assertTrue(tag.getValue().matches("[a-z_]+"), tag.getValue())));
        assertEquals(rejectedReasons, reasonsOf("rejected"));
        assertEquals(Set.of("none"), reasonsOf("completed"));
        assertEquals(Set.of("none"), reasonsOf("resent"));
    }

    @Test
    @DisplayName("counting after the zero adds one and creates no new series")
    void countingAddsOneAndNoNewSeries() {
        int before = registry.get(CoinsReversalMetrics.REVERSAL).counters().size();

        metrics.completed();
        metrics.resent();
        metrics.rejected(CoinLedgerReversalRejectionReason.ALREADY_REVERSED);

        assertEquals(1, count("completed", "none"));
        assertEquals(1, count("resent", "none"));
        assertEquals(1, count("rejected", "already_reversed"));
        assertEquals(before, registry.get(CoinsReversalMetrics.REVERSAL).counters().size());
    }

    private double count(String result, String reason) {
        return registry.get(CoinsReversalMetrics.REVERSAL).tag("result", result)
                .tag("reason", reason).counter().count();
    }

    private Set<String> reasonsOf(String result) {
        return registry.get(CoinsReversalMetrics.REVERSAL).tag("result", result).counters().stream()
                .map(counter -> counter.getId().getTag("reason"))
                .collect(Collectors.toSet());
    }
}
