package ar.edu.utn.frc.tup.p4.metrics;

import ar.edu.utn.frc.tup.p4.configs.AnalyticReadMetrics;
import ar.edu.utn.frc.tup.p4.configs.CriticalLogMetrics;
import ar.edu.utn.frc.tup.p4.configs.InstanceLockMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.OrganizationAssertionMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.CourseAuthorizationMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.GatewayMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsGrantMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReversalMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestCoinPrizeMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LivesReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Grafana dashboard and the code agree on the metric names
 * (docs/observability/metrics.md): a query never names a metric that no class
 * publishes, and every metric of the list has a panel. The list is explicit
 * because it also says the type of each metric, but it cannot fall behind:
 * a metric declared in a *Metrics class and missing here fails the build.
 */
class GrafanaDashboardTest {

    private static final Path DASHBOARD = Path.of("docs/observability/grafana/accounting-dashboard.json");

    private static final Path MAIN_SOURCES = Path.of("src/main/java");

    /** Alert rules for Prometheus (#511, OBS-08): they name the same metrics as the panels. */
    private static final Path ALERT_RULES = Path.of("docs/observability/alerts/accounting-alerts.yml");

    /** What Prometheus appends to a Micrometer name, by meter type. */
    private enum Meter {
        COUNTER("_total"),
        /** Plain, or with its base unit. */
        GAUGE("", "_seconds"),
        TIMER("_seconds_count", "_seconds_sum", "_seconds_max"),
        /** A timer that also publishes buckets, so a panel can ask for a percentile. */
        TIMER_WITH_HISTOGRAM("_seconds_count", "_seconds_sum", "_seconds_max", "_seconds_bucket");

        private final Set<String> suffixes;

        Meter(String... suffixes) {
            this.suffixes = Set.of(suffixes);
        }
    }

    /** Micrometer name and type of every metric of Accounting. */
    private static final Map<String, Meter> METRICS = Map.ofEntries(
            Map.entry(CoinsCreditMetrics.CREDIT, Meter.COUNTER),
            Map.entry(CoinsDebitMetrics.DEBIT, Meter.COUNTER),
            Map.entry(CoinsGrantMetrics.GRANT, Meter.COUNTER),
            Map.entry(CoinsReversalMetrics.REVERSAL, Meter.COUNTER),
            Map.entry(PurchaseRefundMetrics.PURCHASE_REFUND, Meter.COUNTER),
            Map.entry(ChestCoinPrizeMetrics.CHEST_COIN_PRIZE, Meter.COUNTER),
            Map.entry(CoinsReconciliationMetrics.RUNS, Meter.COUNTER),
            Map.entry(CoinsReconciliationMetrics.ACCOUNTS, Meter.COUNTER),
            Map.entry(CoinsReconciliationMetrics.DISCREPANCIES, Meter.COUNTER),
            Map.entry(CoinsReconciliationMetrics.DURATION, Meter.TIMER),
            Map.entry(CoinsReconciliationMetrics.LAST_RUN, Meter.GAUGE),
            Map.entry(LivesMetrics.PURCHASE, Meter.COUNTER),
            Map.entry(LivesMetrics.MOVEMENTS, Meter.COUNTER),
            Map.entry(LivesReconciliationMetrics.RUNS, Meter.COUNTER),
            Map.entry(LivesReconciliationMetrics.ACCOUNTS, Meter.COUNTER),
            Map.entry(LivesReconciliationMetrics.DISCREPANCIES, Meter.COUNTER),
            Map.entry(LivesReconciliationMetrics.DURATION, Meter.TIMER),
            Map.entry(LivesReconciliationMetrics.LAST_RUN, Meter.GAUGE),
            Map.entry(ChallengeReservationMetrics.RESERVATIONS, Meter.COUNTER),
            Map.entry(StaleReservationMetrics.STALE_RESERVATIONS, Meter.COUNTER),
            Map.entry(StaleReservationMetrics.RUNS, Meter.COUNTER),
            Map.entry(InventoryMetrics.CREDIT, Meter.COUNTER),
            Map.entry(InventoryMetrics.CONSUMPTION, Meter.COUNTER),
            Map.entry(InventoryMetrics.EQUIPMENT, Meter.COUNTER),
            Map.entry(InventoryMetrics.REVOCATION, Meter.COUNTER),
            Map.entry(InventoryMetrics.EXPIRATION_RUNS, Meter.COUNTER),
            Map.entry(InventoryMetrics.EXPIRATION_ITEMS, Meter.COUNTER),
            Map.entry(ChallengeLiquidationMetrics.LIQUIDATION, Meter.COUNTER),
            Map.entry(CoinHoldMetrics.COMMANDS, Meter.COUNTER),
            Map.entry(CoinHoldMetrics.EXPIRATION_RUNS, Meter.COUNTER),
            Map.entry(CoinHoldMetrics.EXPIRATION_HOLDS, Meter.COUNTER),
            Map.entry(CoinHoldMetrics.PARAMETERS_REFRESH, Meter.COUNTER),
            Map.entry(Par12Metrics.CACHE_METRIC, Meter.COUNTER),
            Map.entry(Par12Metrics.FETCH_METRIC, Meter.COUNTER),
            Map.entry(CourseAuthorizationMetrics.AUTHORIZATION, Meter.COUNTER),
            Map.entry(CourseAuthorizationMetrics.COURSES_CALL, Meter.TIMER),
            Map.entry(AccountLifecycleMetrics.LIFECYCLE, Meter.COUNTER),
            Map.entry(AccountLifecycleMetrics.ARCHIVE_FAILURES, Meter.COUNTER),
            Map.entry(AccountLifecycleMetrics.ARCHIVE_PENDING_COHORTS, Meter.GAUGE),
            Map.entry(ReservedReconciliationMetrics.RUNS, Meter.COUNTER),
            Map.entry(ReservedReconciliationMetrics.DISCREPANCIES, Meter.COUNTER),
            Map.entry(ReservedReconciliationMetrics.TRUNCATED, Meter.COUNTER),
            Map.entry(ReservedReconciliationMetrics.LAST_RUN, Meter.GAUGE),
            Map.entry(OrganizationAssertionMetrics.ORGANIZATION_ASSERTION, Meter.COUNTER),
            Map.entry(GatewayMetrics.REQUESTS, Meter.TIMER),
            Map.entry(GatewayMetrics.CIRCUIT_OPEN, Meter.GAUGE),
            Map.entry(MessagingMetrics.OUTBOX_PENDING, Meter.GAUGE),
            Map.entry(MessagingMetrics.OUTBOX_OLDEST_PENDING_AGE, Meter.GAUGE),
            Map.entry(MessagingMetrics.OUTBOX_PUBLISH, Meter.COUNTER),
            Map.entry(MessagingMetrics.OUTBOX_PUBLISH_LAG, Meter.TIMER_WITH_HISTOGRAM),
            Map.entry(MessagingMetrics.INBOUND_MESSAGES, Meter.COUNTER),
            Map.entry(MessagingMetrics.INBOUND_DUPLICATE, Meter.COUNTER),
            Map.entry(MessagingMetrics.INBOUND_DISABLED, Meter.COUNTER),
            Map.entry(MessagingMetrics.DEAD_LETTER, Meter.COUNTER),
            Map.entry(MessagingMetrics.OUTBOX_CLEANUP, Meter.COUNTER),
            Map.entry(AuditMetrics.LINES, Meter.COUNTER),
            Map.entry(CriticalLogMetrics.CRITICAL, Meter.COUNTER),
            Map.entry(InstanceLockMetrics.HELD, Meter.GAUGE),
            Map.entry(AuditMetrics.TABLE_ROWS, Meter.GAUGE),
            Map.entry(AuditMetrics.TABLE_BYTES, Meter.GAUGE),
            Map.entry(AuditMetrics.RETENTION_ROWS, Meter.COUNTER),
            Map.entry(AuditMetrics.RETENTION_RUNS, Meter.COUNTER),
            Map.entry(AnalyticReadMetrics.REJECTED, Meter.COUNTER));

    /** A metric name as a *Metrics class declares it: a whole string literal. */
    private static final Pattern DECLARED_METRIC = Pattern.compile("\"(accounting(?:\\.[a-z0-9_]+)+)\"");

    private static final Pattern ACCOUNTING_METRIC = Pattern.compile("accounting_[a-z0-9_]+");

    private static final String JOB_FILTER = "job=\"$job\"";

    private static JsonNode dashboard;

    private static List<String> queries;

    @BeforeAll
    static void readDashboard() throws IOException {
        dashboard = new ObjectMapper().readTree(Files.readString(DASHBOARD));
        queries = new ArrayList<>();
        for (JsonNode panel : dashboard.path("panels")) {
            for (JsonNode target : panel.path("targets")) {
                queries.add(target.path("expr").asText());
            }
        }
    }

    @Test
    @DisplayName("the platform finds it as Accounting, with the job variable it scrapes us with")
    void identityAndJobVariable() {
        assertEquals("Accounting", dashboard.path("title").asText());
        assertEquals("accounting-service", dashboard.path("uid").asText());

        JsonNode variable = dashboard.path("templating").path("list").get(0);
        assertEquals("job", variable.path("name").asText());
        assertEquals("accounting-service", variable.path("current").path("value").asText());
    }

    @Test
    @DisplayName("every panel has a query, filtered by the job variable")
    void everyQueryFiltersByJob() {
        assertFalse(queries.isEmpty());
        for (JsonNode panel : dashboard.path("panels")) {
            if (!"row".equals(panel.path("type").asText())) {
                assertFalse(panel.path("targets").isEmpty(), panel.path("title").asText() + " has no query");
            }
        }
        for (String query : queries) {
            assertTrue(query.contains(JOB_FILTER), "not filtered by job: " + query);
        }
    }

    @Test
    @DisplayName("a query only names metrics that the code publishes")
    void queriesOnlyNameKnownMetrics() {
        for (String query : queries) {
            Matcher matcher = ACCOUNTING_METRIC.matcher(query);
            while (matcher.find()) {
                assertTrue(isPublished(matcher.group()),
                        matcher.group() + " is not a metric of Accounting: " + query);
            }
        }
    }

    @Test
    @DisplayName("every metric has at least one panel")
    void everyMetricHasAPanel() {
        Set<String> withoutPanel = new TreeSet<>();
        for (String metric : METRICS.keySet()) {
            if (queries.stream().noneMatch(query -> namesMetric(query, metric))) {
                withoutPanel.add(metric);
            }
        }
        assertEquals(Set.of(), withoutPanel);
    }

    @Test
    @DisplayName("every metric that a *Metrics class declares is in the list")
    void everyDeclaredMetricIsListed() throws IOException {
        Set<String> declared = new TreeSet<>();
        try (Stream<Path> sources = Files.walk(MAIN_SOURCES)) {
            for (Path source : sources.filter(path -> path.toString().endsWith("Metrics.java")).toList()) {
                Matcher matcher = DECLARED_METRIC.matcher(Files.readString(source));
                while (matcher.find()) {
                    declared.add(matcher.group(1));
                }
            }
        }
        assertEquals(new TreeSet<>(METRICS.keySet()), declared);
    }

    // A renamed metric would leave an alert that never fires, without any error.
    @Test
    @DisplayName("every accounting metric an alert rule names is published, with a suffix of its type")
    void alertRulesNamePublishedMetrics() throws IOException {
        Matcher matcher = ACCOUNTING_METRIC.matcher(Files.readString(ALERT_RULES));
        Set<String> named = new TreeSet<>();
        while (matcher.find()) {
            named.add(matcher.group());
        }
        assertFalse(named.isEmpty(), "the alert rules name no accounting metric");
        Set<String> unknown = new TreeSet<>();
        for (String metric : named) {
            if (!isPublished(metric)) {
                unknown.add(metric);
            }
        }
        assertEquals(Set.of(), unknown);
    }

    // Grafana keys a panel by its id (links, edits, alerts): two panels with the
    // same id are one for it. Two panels on the same cells hide each other.
    @Test
    @DisplayName("every panel has its own id and its own place in the grid")
    void panelsHaveUniqueIdsAndDoNotOverlap() {
        Set<Integer> ids = new HashSet<>();
        Map<String, String> cells = new HashMap<>();
        Set<String> problems = new TreeSet<>();
        for (JsonNode panel : dashboard.path("panels")) {
            String title = panel.path("title").asText();
            if (!ids.add(panel.path("id").asInt())) {
                problems.add("repeated id " + panel.path("id").asInt() + ": " + title);
            }
            JsonNode grid = panel.path("gridPos");
            for (int y = grid.path("y").asInt(); y < grid.path("y").asInt() + grid.path("h").asInt(); y++) {
                for (int x = grid.path("x").asInt(); x < grid.path("x").asInt() + grid.path("w").asInt(); x++) {
                    String other = cells.putIfAbsent(x + "," + y, title);
                    if (other != null) {
                        problems.add(title + " overlaps " + other);
                    }
                }
            }
        }
        assertEquals(Set.of(), problems);
    }

    private static boolean isPublished(String prometheusName) {
        return METRICS.keySet().stream().anyMatch(metric -> isSeriesOf(prometheusName, metric));
    }

    private static boolean namesMetric(String query, String metric) {
        Matcher matcher = ACCOUNTING_METRIC.matcher(query);
        while (matcher.find()) {
            if (isSeriesOf(matcher.group(), metric)) {
                return true;
            }
        }
        return false;
    }

    /** True if that Prometheus name is the metric plus a suffix of its type. */
    private static boolean isSeriesOf(String prometheusName, String metric) {
        String name = metric.replace('.', '_');
        return prometheusName.startsWith(name)
                && METRICS.get(metric).suffixes.contains(prometheusName.substring(name.length()));
    }
}
