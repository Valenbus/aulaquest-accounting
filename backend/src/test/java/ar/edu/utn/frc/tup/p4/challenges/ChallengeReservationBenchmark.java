package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.challenges.ConcurrentReservations.Call;
import ar.edu.utn.frc.tup.p4.challenges.ConcurrentReservations.Run;
import com.zaxxer.hikari.HikariDataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.MvcResult;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Medicion de la reserva de desafio, contra el MySQL de Testcontainers y por
 * el endpoint real con MockMvc (sin los hilos de Tomcat ni la serializacion
 * HTTP). No es un test del build: el nombre no termina en Test. A mano:
 *
 * <pre>./mvnw test -Dtest=ChallengeReservationBenchmark -Djacoco.skip=true</pre>
 *
 * <p>Los datos se cargan por los caminos de la aplicacion (alta de cuenta,
 * compra y equipamiento de items) y el resultado va a
 * target/benchmark/challenge-reservation.txt. Se resume en
 * docs/observability/metrics.md, seccion "Reserva de desafio".</p>
 */
class ChallengeReservationBenchmark extends AbstractChallengeFlowMySqlIntegrationTest {

    /** El log de los tests no muestra INFO: el resultado va a un archivo. */
    private static final Path RESULTS = Path.of("target", "benchmark", "challenge-reservation.txt");
    private static final String ITEM_TYPE = "BOOST_XP";
    private static final String ITEM_EFFECT = "BOOST_XP";
    private static final int WARMUP = 3;
    private static final int RUNS = 7;
    private static final int[] ITEM_COUNTS = {0, 3, 10, 30};
    private static final int[] THREADS = {4, 8, 16, 32};
    private static final int NOISE_ACCOUNTS = Integer.getInteger("benchmark.noiseAccounts", 20);

    @Autowired
    private DataSource dataSource;

    @Test
    void measureNewReservation() throws Exception {
        writeEnvironment();
        for (int items : ITEM_COUNTS) {
            for (boolean lifeAtStake : new boolean[] {false, true}) {
                List<Long> micros = new ArrayList<>();
                for (int i = 0; i < WARMUP + RUNS; i++) {
                    Fixture account = accountWithItems(items);
                    long elapsed = timedReserve(account, UUID.randomUUID().toString(), lifeAtStake, items);
                    if (i >= WARMUP) {
                        micros.add(elapsed);
                    }
                }
                write("new reservation: items=" + items + " life_at_stake=" + lifeAtStake + " median="
                        + median(micros) / 1000.0 + " ms");
            }
        }
    }

    @Test
    void measureRetry() throws Exception {
        for (int items : new int[] {0, 10}) {
            List<Long> micros = new ArrayList<>();
            for (int i = 0; i < WARMUP + RUNS; i++) {
                Fixture account = accountWithItems(items);
                String attempt = UUID.randomUUID().toString();
                timedReserve(account, attempt, true, items);
                long elapsed = timedReserve(account, attempt, true, items);
                if (i >= WARMUP) {
                    micros.add(elapsed);
                }
            }
            write("retry: items=" + items + " life_at_stake=true median=" + median(micros) / 1000.0 + " ms");
        }
    }

    @Test
    void measureSameAccountConcurrency() throws Exception {
        for (int threads : THREADS) {
            for (boolean tight : new boolean[] {false, true}) {
                int lives = tight ? Math.max(1, threads / 2) : threads;
                List<Long> millis = new ArrayList<>();
                long created = 0;
                long insufficient = 0;
                long busy = 0;
                long other = 0;
                for (int i = 0; i < WARMUP + RUNS; i++) {
                    Fixture account = account(lives);
                    Run run = ConcurrentReservations.fire(callsOnOneAccount(account, threads), mapper);
                    if (i >= WARMUP) {
                        millis.add(run.millis());
                        created += run.count(201);
                        insufficient += run.count(409);
                        busy += run.count(503);
                        other += run.other();
                    }
                }
                write("same account: threads=" + threads + " lives=" + lives + " total median="
                        + median(millis) + " ms; over " + RUNS + " runs: 201=" + created + " 409=" + insufficient
                        + " 503=" + busy + " other=" + other);
            }
        }
    }

    @Test
    void measureDistinctAccountsConcurrency() throws Exception {
        for (int threads : THREADS) {
            List<Long> millis = new ArrayList<>();
            long created = 0;
            long notCreated = 0;
            for (int i = 0; i < WARMUP + RUNS; i++) {
                List<Call> calls = new ArrayList<>();
                for (int t = 0; t < threads; t++) {
                    Fixture account = account(INITIAL_LIVES);
                    String attempt = UUID.randomUUID().toString();
                    calls.add(() -> reserve(account, attempt).andReturn().getResponse());
                }
                Run run = ConcurrentReservations.fire(calls, mapper);
                if (i >= WARMUP) {
                    millis.add(run.millis());
                    created += run.count(201);
                    notCreated += run.outcomes().size() - run.count(201);
                }
            }
            write("distinct accounts: threads=" + threads + " total median=" + median(millis)
                    + " ms; over " + RUNS + " runs: 201=" + created + " not 201=" + notCreated);
        }
    }

    @Test
    void explainTheQueriesOfTheReservationPath() throws Exception {
        explainPath("other accounts with equipped items", false);
    }

    /** Dia de examen: las demas cuentas ya tienen todos sus items en RESERVED. */
    @Test
    void explainTheQueriesWithManyReservedItems() throws Exception {
        explainPath("other accounts with reserved items", true);
    }

    private void explainPath(String label, boolean noiseReserved) throws Exception {
        int items = ITEM_COUNTS[ITEM_COUNTS.length - 1];
        for (int i = 0; i < NOISE_ACCOUNTS; i++) {
            Fixture other = accountWithItems(items);
            if (noiseReserved) {
                timedReserve(other, UUID.randomUUID().toString(), true, items);
            }
        }
        Fixture account = accountWithItems(items);
        String id = account.id().toString();
        String attempt = UUID.randomUUID().toString();
        // Sin esto MySQL decide con estadisticas viejas de una tabla recien cargada.
        analyzeTables();
        write("explain: " + NOISE_ACCOUNTS + " " + label + " with 30 items each, plus the measured one");
        explain("equipped items (before reserving)", "SELECT * FROM inventory_items WHERE account_id = ? "
                + "AND status IN ('EQUIPPED') ORDER BY id", id);
        timedReserve(account, attempt, true, items);
        analyzeTables();
        explain("account lock", "SELECT * FROM student_accounts WHERE student_id = ? "
                + "AND course_cohort_id = ? FOR UPDATE", account.student(), account.course());
        explain("settlement", "SELECT closure_type FROM challenge_settlements WHERE account_id = ? "
                + "AND challenge_id = ? FOR SHARE", id, attempt);
        explain("hold", "SELECT * FROM life_holds WHERE account_id = ? AND challenge_id = ?", id, attempt);
        explain("reserved items", "SELECT * FROM inventory_items WHERE account_id = ? "
                + "AND reserved_challenge_id = ? AND status = 'RESERVED' ORDER BY id", id, attempt);
        List<Long> micros = new ArrayList<>();
        for (int i = 0; i < WARMUP + RUNS; i++) {
            Fixture fresh = accountWithItems(10);
            long elapsed = timedReserve(fresh, UUID.randomUUID().toString(), true, 10);
            if (i >= WARMUP) {
                micros.add(elapsed);
            }
        }
        write("with that data around: new reservation items=10 life_at_stake=true median="
                + median(micros) / 1000.0 + " ms");
    }

    private void analyzeTables() {
        jdbcTemplate.queryForList("ANALYZE TABLE student_accounts, life_holds, "
                + "challenge_settlements, inventory_items");
    }

    private List<Call> callsOnOneAccount(Fixture account, int threads) {
        List<Call> calls = new ArrayList<>();
        for (int t = 0; t < threads; t++) {
            String attempt = UUID.randomUUID().toString();
            calls.add(() -> reserve(account, attempt).andReturn().getResponse());
        }
        return calls;
    }

    /** Cuenta nueva con {@code items} equipados: un item reservado no vuelve a EQUIPPED. */
    private Fixture accountWithItems(int items) {
        Fixture account = account(INITIAL_LIVES);
        for (int i = 0; i < items; i++) {
            buyAndEquipItem(account, ITEM_TYPE, ITEM_EFFECT);
        }
        return account;
    }

    /** Una reserva por el endpoint; devuelve los microsegundos que tardo. */
    private long timedReserve(Fixture account, String attempt, boolean lifeAtStake, int items)
            throws Exception {
        long begin = System.nanoTime();
        MvcResult result = reserve(account, attempt, lifeAtStake).andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(items)).andReturn();
        long elapsed = (System.nanoTime() - begin) / 1000;
        assertEquals(201, result.getResponse().getStatus());
        return elapsed;
    }

    private void explain(String name, String sql, Object... args) throws IOException {
        write("explain " + name + ": " + sql);
        for (Map<String, Object> row : jdbcTemplate.queryForList("EXPLAIN " + sql, args)) {
            write("  table=" + row.get("table") + " type=" + row.get("type") + " key=" + row.get("key")
                    + " rows=" + row.get("rows") + " filtered=" + row.get("filtered")
                    + " extra=" + row.get("Extra"));
        }
        // EXPLAIN ANALYZE ejecuta la consulta y mide las filas reales.
        for (Map<String, Object> row : jdbcTemplate.queryForList("EXPLAIN ANALYZE " + sql, args)) {
            write("  actual: " + String.valueOf(row.get("EXPLAIN")).strip().replace("\n", "\n  actual: "));
        }
    }

    private void writeEnvironment() throws IOException {
        int pool = dataSource instanceof HikariDataSource hikari ? hikari.getMaximumPoolSize() : -1;
        String timeout = jdbcTemplate.queryForObject("SELECT @@SESSION.innodb_lock_wait_timeout", String.class);
        write(Instant.now() + " os=" + System.getProperty("os.name") + " cpus="
                + Runtime.getRuntime().availableProcessors() + " java=" + System.getProperty("java.version")
                + " hikari_pool=" + pool + " innodb_lock_wait_timeout=" + timeout
                + " warmup=" + WARMUP + " runs=" + RUNS);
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
