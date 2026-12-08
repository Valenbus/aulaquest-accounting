package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.coinholds.ConcurrentHoldCommands.Call;
import ar.edu.utn.frc.tup.p4.coinholds.ConcurrentHoldCommands.Run;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import javax.sql.DataSource;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Measurement of the coin-hold commands (HU135 T01 and T02), against the Testcontainers MySQL
 * and through the listeners' entry points, without Kafka. Not a build test: the name does not
 * end in Test. By hand:
 *
 * <pre>./mvnw test -Dtest=CoinHoldBenchmark -Djacoco.skip=true</pre>
 *
 * <p>The results go to target/benchmark/coin-holds.txt and are summarized in
 * docs/observability/metrics.md, section "Holds de monedas". Same method as
 * ChallengeReservationBenchmark: median of the measured runs after a warm-up.</p>
 */
class CoinHoldBenchmark extends AbstractCoinHoldLoadMySqlTest {

    /** The test log does not show INFO: the results go to a file. */
    private static final Path RESULTS = Path.of("target", "benchmark", "coin-holds.txt");
    private static final int WARMUP = 3;
    private static final int RUNS = 7;
    private static final int[] THREADS = {4, 8, 16, 32};
    private static final int[] BATCH_SIZES = {10, 50, 100, 200};
    private static final int BATCH_RUNS = 3;
    private static final int[] DUE_HOLDS = {100, 500, 1000};
    /** The due holds are spread over this many accounts, as in a course after a long weekend. */
    private static final int DUE_ACCOUNTS = 50;
    private static final int NOISE_ACCOUNTS = Integer.getInteger("benchmark.noiseAccounts", 50);
    private static final int NOISE_HOLDS_PER_ACCOUNT = 20;
    private static final String AMOUNT = "10.00";

    @Autowired
    private DataSource dataSource;

    @Test
    void measureEachCommandAlone() throws Exception {
        writeEnvironment();
        measure("create (DIRECT_PURCHASE)", account -> () ->
                create(account, UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, AMOUNT));
        measure("increase (AUCTION_BID)", account -> {
            UUID bid = createdHold(account, HoldOrderType.AUCTION_BID, AMOUNT);
            return () -> increase(bid, "20.00");
        });
        measure("confirm (DIRECT_PURCHASE)", account -> {
            UUID hold = createdHold(account, HoldOrderType.DIRECT_PURCHASE, AMOUNT);
            return () -> confirm(hold);
        });
        measure("release (DIRECT_PURCHASE)", account -> {
            UUID hold = createdHold(account, HoldOrderType.DIRECT_PURCHASE, AMOUNT);
            return () -> release(hold, "PURCHASE_NOT_COMPLETED");
        });
    }

    @Test
    void measureSameAccountConcurrency() throws Exception {
        for (int threads : THREADS) {
            for (boolean tight : new boolean[] {false, true}) {
                // Tight: the balance covers half of the holds; the rest is INSUFFICIENT_BALANCE.
                BigDecimal balance = amount(AMOUNT).multiply(BigDecimal.valueOf(tight ? threads / 2 : threads));
                List<Long> millis = new ArrayList<>();
                long created = 0;
                long insufficient = 0;
                long errors = 0;
                for (int i = 0; i < WARMUP + RUNS; i++) {
                    Account account = account(balance.toPlainString());
                    List<Call> calls = new ArrayList<>();
                    for (int t = 0; t < threads; t++) {
                        calls.add(() -> create(account, UUID.randomUUID().toString(),
                                HoldOrderType.DIRECT_PURCHASE, AMOUNT));
                    }
                    Run run = ConcurrentHoldCommands.fire(calls);
                    if (i >= WARMUP) {
                        millis.add(run.millis());
                        created += run.answered().stream().filter(id -> "HOLD_CREATED".equals(replyTo(id))).count();
                        insufficient += run.answered().stream()
                                .filter(id -> "INSUFFICIENT_BALANCE".equals(rejectionReason(id))).count();
                        errors += run.errors().size();
                    }
                    assertReservedMatchesPending(account);
                }
                write("same account: threads=" + threads + " balance=" + (tight ? "tight" : "plenty")
                        + " total median=" + median(millis) + " ms; over " + RUNS + " runs: created=" + created
                        + " insufficient=" + insufficient + " errors=" + errors);
            }
        }
    }

    @Test
    void measureDistinctAccountsConcurrency() throws Exception {
        for (int threads : THREADS) {
            List<Long> millis = new ArrayList<>();
            long created = 0;
            long errors = 0;
            for (int i = 0; i < WARMUP + RUNS; i++) {
                List<Call> calls = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    Account account = account("1000.00");
                    calls.add(() -> create(account, UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE,
                            AMOUNT));
                }
                Run run = ConcurrentHoldCommands.fire(calls);
                if (i >= WARMUP) {
                    millis.add(run.millis());
                    created += run.answered().stream().filter(id -> "HOLD_CREATED".equals(replyTo(id))).count();
                    errors += run.errors().size();
                }
            }
            write("distinct accounts: threads=" + threads + " total median=" + median(millis) + " ms; over "
                    + RUNS + " runs: created=" + created + " errors=" + errors);
        }
    }

    @Test
    void measureCollectiveBatch() throws Exception {
        for (int size : BATCH_SIZES) {
            List<Long> charge = new ArrayList<>();
            List<Long> resend = new ArrayList<>();
            for (int i = 0; i < 1 + BATCH_RUNS; i++) {
                String goal = UUID.randomUUID().toString();
                List<UUID> contributions = new ArrayList<>();
                for (int c = 0; c < size; c++) {
                    Account account = account("100.00");
                    create(account, goal, HoldOrderType.COLLECTIVE_PURCHASE, AMOUNT);
                    contributions.add(holdOf(account, goal));
                }
                BigDecimal total = amount(AMOUNT).multiply(BigDecimal.valueOf(size));
                long begin = System.nanoTime();
                String first = charge(goal, contributions, total, CollectiveSettlement.GOAL_REACHED);
                long charged = System.nanoTime() - begin;
                begin = System.nanoTime();
                String again = charge(goal, contributions, total, CollectiveSettlement.GOAL_REACHED);
                long resent = System.nanoTime() - begin;
                assertEquals("COLLECTIVE_PURCHASE_CONFIRMED", replyTo(first));
                assertEquals("COLLECTIVE_PURCHASE_CONFIRMED", replyTo(again));
                if (i >= 1) {
                    charge.add(charged / 1000);
                    resend.add(resent / 1000);
                }
            }
            write("collective batch: contributions=" + size + " charge median=" + median(charge) / 1000.0
                    + " ms; resend of the charged goal (HU134) median=" + median(resend) / 1000.0 + " ms");
        }
    }

    @Test
    void measureTheExpirationJob() throws Exception {
        for (int due : DUE_HOLDS) {
            List<Account> owners = new ArrayList<>();
            for (int a = 0; a < DUE_ACCOUNTS; a++) {
                owners.add(account("100000.00"));
            }
            Instant expired = Instant.now().minusSeconds(60);
            for (int h = 0; h < due; h++) {
                dueHold(owners.get(h % DUE_ACCOUNTS), AMOUNT, expired);
            }
            int runs = 0;
            int released = 0;
            long begin = System.nanoTime();
            CoinHoldExpirationRun run;
            do {
                run = expirationJob.expireDueHolds();
                runs++;
                released += run.expired();
                assertEquals(0, run.failed(), "no hold lost to a failure");
            } while (run.listed() > 0);
            long millis = (System.nanoTime() - begin) / 1_000_000;
            // The job works on the whole table: what other test classes left due would count too.
            assertTrue(released >= due, "released " + released + " of " + due);
            write("expiration job: due holds=" + due + " over " + DUE_ACCOUNTS + " accounts, runs=" + runs
                    + " (the last one finds nothing), total=" + millis + " ms, per hold="
                    + String.format("%.2f", (double) millis / due) + " ms");
            for (Account owner : owners) {
                assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ? AND status = 'PENDING'",
                        owner.id().toString()), "every due hold was released");
                assertReservedMatchesPending(owner);
            }
        }
    }

    @Test
    void explainTheQueriesThatDoNotFilterByAccount() throws Exception {
        String goal = UUID.randomUUID().toString();
        Account member = account("1000.00");
        create(member, goal, HoldOrderType.COLLECTIVE_PURCHASE, AMOUNT);
        for (int a = 0; a < NOISE_ACCOUNTS; a++) {
            Account other = account("100000.00");
            for (int h = 0; h < NOISE_HOLDS_PER_ACCOUNT; h++) {
                // A third due, the rest alive; a part of each moved to a terminal state below.
                Instant expiresAt = h % 3 == 0 ? Instant.now().minusSeconds(3600) : Instant.now().plusSeconds(3600);
                dueHold(other, AMOUNT, expiresAt);
            }
        }
        // Terminal noise straight in the table, so the statuses look like a course in use. Fixture-only.
        jdbc.update("UPDATE coin_holds SET status = 'COMMITTED' WHERE course_id = ? AND MOD(CRC32(id), 3) = 1",
                course);
        jdbc.update("UPDATE coin_holds SET status = 'RELEASED', release_reason = 'AUCTION_LOST' WHERE course_id = ? "
                + "AND MOD(CRC32(id), 3) = 2 AND status = 'PENDING'", course);
        jdbc.queryForList("ANALYZE TABLE coin_holds");
        write("explain: " + NOISE_ACCOUNTS + " accounts with " + NOISE_HOLDS_PER_ACCOUNT + " holds each ("
                + count("SELECT COUNT(*) FROM coin_holds") + " rows in coin_holds)");
        explain("pending holds of an order (extension, collective pre-check)", "SELECT * FROM coin_holds "
                + "WHERE course_id = ? AND order_id = ? AND status = 'PENDING' ORDER BY account_id, id", course, goal);
        explain("committed holds of an order (HU134 resend)", "SELECT * FROM coin_holds WHERE course_id = ? "
                + "AND order_id = ? AND status = 'COMMITTED' ORDER BY account_id, id", course, goal);
        explain("due PENDING holds (expiration job)", "SELECT id FROM coin_holds WHERE status = 'PENDING' "
                + "AND expires_at < ? ORDER BY expires_at, id LIMIT 100", Timestamp.from(Instant.now()));
        explain("pending holds of an account (deactivation, student query)", "SELECT * FROM coin_holds "
                + "WHERE account_id = ? AND status = 'PENDING' ORDER BY expires_at, id", member.id().toString());
        explain("hold of an account and order (create)", "SELECT * FROM coin_holds WHERE account_id = ? "
                + "AND order_id = ?", member.id().toString(), goal);
    }

    /**
     * Times one command, each run on a new account so no run waits for another's rows.
     * @param name label of the line
     * @param prepare builds what the measured call needs and returns the call
     */
    private void measure(String name, Function<Account, Call> prepare) throws Exception {
        List<Long> micros = new ArrayList<>();
        for (int i = 0; i < WARMUP + RUNS; i++) {
            Call call = prepare.apply(account("1000.00"));
            long begin = System.nanoTime();
            String eventId = call.perform();
            long elapsed = (System.nanoTime() - begin) / 1000;
            assertNotNull(replyTo(eventId), name + " got no reply");
            assertNull(rejectionReason(eventId), name + " was rejected");
            if (i >= WARMUP) {
                micros.add(elapsed);
            }
        }
        write("alone: " + name + " median=" + median(micros) / 1000.0 + " ms");
    }

    private void explain(String name, String sql, Object... args) throws IOException {
        write("explain " + name + ": " + sql);
        for (Map<String, Object> row : jdbc.queryForList("EXPLAIN " + sql, args)) {
            write("  table=" + row.get("table") + " type=" + row.get("type") + " key=" + row.get("key")
                    + " rows=" + row.get("rows") + " filtered=" + row.get("filtered") + " extra=" + row.get("Extra"));
        }
        // EXPLAIN ANALYZE runs the query and reports the rows actually read.
        for (Map<String, Object> row : jdbc.queryForList("EXPLAIN ANALYZE " + sql, args)) {
            write("  actual: " + String.valueOf(row.get("EXPLAIN")).strip().replace("\n", "\n  actual: "));
        }
    }

    private void writeEnvironment() throws IOException {
        int pool = dataSource instanceof HikariDataSource hikari ? hikari.getMaximumPoolSize() : -1;
        String timeout = jdbc.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", String.class);
        write(Instant.now() + " os=" + System.getProperty("os.name") + " cpus="
                + Runtime.getRuntime().availableProcessors() + " java=" + System.getProperty("java.version")
                + " hikari_pool=" + pool + " innodb_lock_wait_timeout=" + timeout + " warmup=" + WARMUP
                + " runs=" + RUNS);
    }

    private static long median(List<Long> values) {
        List<Long> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        return sorted.get(sorted.size() / 2);
    }

    private static void write(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.println("BENCHMARK " + line);
    }
}
