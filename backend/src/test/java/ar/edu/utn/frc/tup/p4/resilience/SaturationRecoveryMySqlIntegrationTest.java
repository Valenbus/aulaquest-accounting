package ar.edu.utn.frc.tup.p4.resilience;

import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import com.zaxxer.hikari.HikariPoolMXBean;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;
import javax.sql.DataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * RES-05 of docs/test-plans/12-resiliencia-casos-borde.md, against the real HTTP
 * server (Tomcat with its 50 threads), the real pool of 30 connections and MySQL:
 * 50 simultaneous requests while the 30 connections are taken, and while an
 * account is locked. Each request has to answer within a measured bound with a
 * 503 and Retry-After, nothing is half written, and once the resources are free
 * the endpoint answers again and the pool goes back to where it was.
 *
 * <p>The endpoint is Motor's reservation (POST .../challenge-reservations): it
 * writes and locks the account, so it is the one that waits both for the pool
 * and for the lock. Each test appends one line with the timings (p50, p95, max)
 * to target/benchmark/res-05.txt, so the run can be read back.</p>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestPropertySource(properties = {
        // The values of src/main/resources/application.properties: the test one replaces that file,
        // so without these the pool would be Hikari's default (10 connections, 30 s of wait).
        "spring.datasource.hikari.maximum-pool-size=30",
        "spring.datasource.hikari.connection-timeout=3000",
        "server.tomcat.threads.max=50",
        "server.tomcat.accept-count=50",
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class SaturationRecoveryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    /** Simultaneous requests of RES-05, as many as Tomcat threads. */
    private static final int REQUESTS = 50;
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    /**
     * Longest wait a request can add up: the pool (connection-timeout, 3 s) and then the
     * lock (innodb_lock_wait_timeout, 5 s), plus a margin for a loaded build machine.
     */
    private static final Duration ANSWER_BOUND = Duration.ofSeconds(15);
    /** How long the pool has to go back to its level once everything is released. */
    private static final Duration RECOVERY_BOUND = Duration.ofSeconds(10);
    private static final String SERVICE_BUSY_RETRY_AFTER = "2";
    private static final String LOCK_BUSY_RETRY_AFTER = "1";
    private static final int SERVICE_UNAVAILABLE = 503;
    private static final int CREATED = 201;
    private static final long POLL_MILLIS = 50;
    /** Where each run leaves its timings, like the reconciliation benchmark. */
    private static final Path RESULTS = Path.of("target", "benchmark", "res-05.txt");

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private DataSource dataSource;

    /**
     * HTTP/1.1, as the Gateway calls the service. With the default (HTTP/2 tried by an upgrade on
     * the first request) the client holds the other 49 until the first one answers, and every
     * measured time adds that wait.
     */
    private final HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5)).build();
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<UUID> createdAccounts = new ArrayList<>();

    /**
     * One real reservation before measuring, with the pool free: the first request of a fresh
     * server starts the web layer and the reservation path, which took seconds and was counted
     * in the answers of whichever test ran first.
     */
    @BeforeEach
    void warmUp() {
        Answer warmUp = send(account(), UUID.randomUUID().toString()).join();
        assertEquals(CREATED, warmUp.status(), "the warm-up reservation: " + warmUp.body());
    }

    /** Fixture-only DELETE: the application never deletes holds nor accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD' AND aggregate_id IN"
                    + " (SELECT id FROM life_holds WHERE account_id = ?)", account.toString());
            jdbc.update("DELETE FROM life_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    @Test
    @DisplayName("RES-05: with the 30 connections taken, 50 requests answer 503 with Retry-After in time and write nothing")
    void withEveryConnectionTakenEachRequestAnswersBusyInTimeAndWritesNothing() throws Exception {
        Fixture account = account();
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
        int baseline = pool.getActiveConnections();

        List<Answer> answers;
        List<Connection> held = new ArrayList<>();
        try {
            while (pool.getActiveConnections() < hikari.getMaximumPoolSize()) {
                held.add(hikari.getConnection());
            }
            answers = fire(account);
        } finally {
            for (Connection connection : held) {
                connection.close();
            }
        }

        record("pool taken: " + Answer.summary(answers));
        assertAll(
                () -> assertTrue(answers.stream().allMatch(answer -> answer.status() == SERVICE_UNAVAILABLE),
                        "every request is a 503: " + Answer.statuses(answers)),
                () -> assertTrue(answers.stream().allMatch(answer -> SERVICE_BUSY_RETRY_AFTER.equals(answer.retryAfter())),
                        "every 503 says when to retry"),
                () -> assertTrue(answers.stream().allMatch(answer -> "SERVICE_BUSY".equals(answer.error())),
                        "every 503 is the busy pool"),
                () -> assertTrue(Answer.slowest(answers).compareTo(ANSWER_BOUND) <= 0,
                        "the slowest answer took " + Answer.slowest(answers)),
                () -> assertNothingWritten(account));
        assertRecovers(account, pool, baseline);
    }

    @Test
    @DisplayName("RES-05: 50 requests on a locked account take the pool, answer 503 with Retry-After in time and write nothing")
    void requestsOnALockedAccountAnswerInTimeAndWriteNothing() throws Exception {
        Fixture account = account();
        HikariDataSource hikari = dataSource.unwrap(HikariDataSource.class);
        HikariPoolMXBean pool = hikari.getHikariPoolMXBean();
        int baseline = pool.getActiveConnections();

        List<Answer> answers;
        // Outside the pool, as another instance or a long transaction would hold it.
        try (Connection holder = DriverManager.getConnection(hikari.getJdbcUrl(), username(), password())) {
            holder.setAutoCommit(false);
            lock(holder, account);
            answers = fire(account);
            holder.rollback();
        }

        record("account locked: " + Answer.summary(answers));
        long lockBusy = answers.stream().filter(answer -> "RESERVATION_IN_PROGRESS".equals(answer.reason())).count();
        long poolBusy = answers.stream().filter(answer -> "SERVICE_BUSY".equals(answer.error())).count();
        assertAll(
                () -> assertTrue(answers.stream().allMatch(answer -> answer.status() == SERVICE_UNAVAILABLE),
                        "every request is a 503: " + Answer.statuses(answers)),
                () -> assertEquals(REQUESTS, lockBusy + poolBusy,
                        "each 503 is the lock (RESERVATION_IN_PROGRESS) or the pool (SERVICE_BUSY)"),
                () -> assertTrue(lockBusy > 0, "some requests got a connection and waited for the lock"),
                () -> assertTrue(answers.stream()
                                .filter(answer -> "RESERVATION_IN_PROGRESS".equals(answer.reason()))
                                .allMatch(answer -> LOCK_BUSY_RETRY_AFTER.equals(answer.retryAfter())),
                        "a lock wait says to retry in 1 s"),
                () -> assertTrue(answers.stream()
                                .filter(answer -> "SERVICE_BUSY".equals(answer.error()))
                                .allMatch(answer -> SERVICE_BUSY_RETRY_AFTER.equals(answer.retryAfter())),
                        "a busy pool says to retry in 2 s"),
                () -> assertTrue(Answer.slowest(answers).compareTo(ANSWER_BOUND) <= 0,
                        "the slowest answer took " + Answer.slowest(answers)),
                () -> assertNothingWritten(account));
        assertRecovers(account, pool, baseline);
    }

    /** Once the resources are free: the pool goes back to its level and the same request is created. */
    private void assertRecovers(Fixture account, HikariPoolMXBean pool, int baseline) throws Exception {
        awaitTrue(() -> pool.getActiveConnections() <= baseline, "the pool goes back to " + baseline + " active");
        Answer control = send(account, UUID.randomUUID().toString()).join();
        assertEquals(CREATED, control.status(), "the endpoint answers again: " + control.body());
        assertEquals(1, reservedLives(account), "the control request reserved its life");
        awaitTrue(() -> pool.getActiveConnections() <= baseline, "the pool goes back to " + baseline + " active");
    }

    private void assertNothingWritten(Fixture account) {
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?", Integer.class,
                account.id().toString()), "no hold was written");
        assertEquals(0, reservedLives(account), "no life was reserved");
    }

    private int reservedLives(Fixture account) {
        return jdbc.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?", Integer.class,
                account.id().toString());
    }

    private static void lock(Connection holder, Fixture account) throws SQLException {
        try (PreparedStatement select = holder.prepareStatement(
                "SELECT id FROM student_accounts WHERE id = ? FOR UPDATE")) {
            select.setString(1, account.id().toString());
            select.executeQuery().close();
        }
    }

    /** The 50 requests at once, each on its own attempt of the same account. */
    private List<Answer> fire(Fixture account) {
        List<CompletableFuture<Answer>> pending = new ArrayList<>(REQUESTS);
        for (int index = 0; index < REQUESTS; index++) {
            pending.add(send(account, UUID.randomUUID().toString()));
        }
        return pending.stream().map(CompletableFuture::join).toList();
    }

    private CompletableFuture<Answer> send(Fixture account, String attempt) {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port
                        + "/api/accounting/courses/" + account.course() + "/challenge-reservations"))
                .timeout(ANSWER_BOUND.multipliedBy(2))
                .header("Content-Type", "application/json")
                .header("X-Principal-Type", "service")
                .header("X-Service-Id", "challenges-engine")
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.reservation.write")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                         "content_type": "PRACTICAL", "life_at_stake": true}
                        """.formatted(account.student(), attempt)))
                .build();
        long started = System.nanoTime();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(response -> toAnswer(response, Duration.ofNanos(System.nanoTime() - started)));
    }

    private Answer toAnswer(HttpResponse<String> response, Duration took) {
        JsonNode body;
        try {
            body = mapper.readTree(response.body());
        } catch (com.fasterxml.jackson.core.JsonProcessingException unreadable) {
            body = mapper.createObjectNode();
        }
        return new Answer(response.statusCode(), response.headers().firstValue("Retry-After").orElse(null),
                body.path("error").asText(null), body.path("reason").asText(null), response.body(), took);
    }

    private static void record(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, "RES-05 " + line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }

    private static void awaitTrue(BooleanSupplier condition, String what) throws InterruptedException {
        long deadline = System.nanoTime() + RECOVERY_BOUND.toNanos();
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() > deadline) {
                throw new AssertionError("Not within " + RECOVERY_BOUND + ": " + what);
            }
            Thread.sleep(POLL_MILLIS);
        }
    }

    private Fixture account() {
        Fixture account = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " current_lives, is_active, created_user, last_updated_user) VALUES (?, ?, ?, ?, ?, 3, true, ?, ?)",
                account.id().toString(), TestOrganizations.TEST_ORGANIZATION_ID, account.student(), account.course(),
                UUID.randomUUID().toString(), USER, USER);
        createdAccounts.add(account.id());
        return account;
    }

    private record Fixture(UUID id, String student, String course) {
    }

    /**
     * What one request got back.
     * @param status HTTP status
     * @param retryAfter the Retry-After header, or null
     * @param error the error of an ErrorApi body, or null
     * @param reason the reason of a reservation rejection body, or null
     * @param body the raw body, for the messages
     * @param took measured with a monotonic clock, from the send to the whole answer
     */
    private record Answer(int status, String retryAfter, String error, String reason, String body, Duration took) {

        static Duration slowest(List<Answer> answers) {
            return answers.stream().map(Answer::took).max(Comparator.naturalOrder()).orElse(Duration.ZERO);
        }

        static String statuses(List<Answer> answers) {
            return answers.stream().map(answer -> answer.status() + " " + answer.error() + "/" + answer.reason())
                    .distinct().toList().toString();
        }

        static String summary(List<Answer> answers) {
            List<Long> millis = answers.stream().map(answer -> answer.took().toMillis()).sorted().toList();
            return "requests=" + millis.size() + " statuses=" + statuses(answers)
                    + " p50=" + percentile(millis, 50) + "ms p95=" + percentile(millis, 95)
                    + "ms max=" + millis.get(millis.size() - 1) + "ms";
        }

        private static long percentile(List<Long> sorted, int percent) {
            int index = (int) Math.ceil(percent / 100.0 * sorted.size()) - 1;
            return sorted.get(Math.max(0, index));
        }
    }
}
