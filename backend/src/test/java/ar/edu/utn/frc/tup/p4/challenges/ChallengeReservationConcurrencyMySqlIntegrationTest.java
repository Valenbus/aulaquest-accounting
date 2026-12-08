package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.challenges.ConcurrentReservations.Call;
import ar.edu.utn.frc.tup.p4.challenges.ConcurrentReservations.Run;
import ar.edu.utn.frc.tup.p4.support.HikariPoolTimeout;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLTransientConnectionException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * La reserva bajo contencion, contra MySQL real: un lock de cuenta que no se
 * consigue a tiempo, el pool de conexiones agotado, muchos pedidos sobre una
 * misma cuenta y muchos sobre cuentas distintas. Pasa por el endpoint y la cadena de seguridad con MockMvc,
 * asi que el pool de conexiones y el lock de 5 s intervienen, pero no los hilos
 * de Tomcat. Sin aserciones de tiempo: solo cuentan codigos y filas.
 */
class ChallengeReservationConcurrencyMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final int SAME_ACCOUNT_REQUESTS = 24;
    private static final int SAME_ACCOUNT_LIVES = 6;
    private static final int DISTINCT_ACCOUNTS = 16;
    private static final long WAIT_SECONDS = 60;
    private static final long POOL_WAIT_MILLIS = 250;

    @Autowired
    private DataSource dataSource;

    @Test
    void aLockHeldPastTheTimeoutIs503AndTheSameReservationWorksOnceReleased() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        try {
            Future<?> holding = holder.submit(() -> holdAccountLock(account, locked, release));
            assertTrue(locked.await(WAIT_SECONDS, TimeUnit.SECONDS), "the lock was never taken");

            reserve(account, attempt)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().exists("Retry-After"))
                    .andExpect(jsonPath("$.reason").value("RESERVATION_IN_PROGRESS"))
                    .andExpect(jsonPath("$.code").value("ACCOUNTING_RESERVATION_IN_PROGRESS"));

            assertEquals(0, holdCount(account));
            assertEquals(0, intColumn(account, "reserved_lives"));

            release.countDown();
            holding.get(WAIT_SECONDS, TimeUnit.SECONDS);
            reserve(account, attempt).andExpect(status().isCreated());
            assertEquals(1, holdCount(account));
            assertEquals(1, intColumn(account, "reserved_lives"));
        } finally {
            release.countDown();
            holder.shutdownNow();
        }
    }

    @Test
    void manyAttemptsOnOneAccountNeverEndIn500AndReservedLivesMatchTheHolds() throws Exception {
        Fixture account = account(SAME_ACCOUNT_LIVES);
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < SAME_ACCOUNT_REQUESTS; i++) {
            String attempt = UUID.randomUUID().toString();
            calls.add(() -> reserve(account, attempt).andReturn().getResponse());
        }

        Run run = ConcurrentReservations.fire(calls, mapper);

        assertEquals(0, run.other(), "only 201, 409 and 503 are possible: " + run.outcomes());
        assertTrue(run.outcomes().stream().filter(o -> o.status() == 409)
                .allMatch(o -> "INSUFFICIENT_LIVES".equals(o.reason())), run.outcomes().toString());
        assertEquals(run.count(201), pendingHolds(account));
        assertEquals(pendingHolds(account), intColumn(account, "reserved_lives"));
        assertTrue(run.count(201) <= SAME_ACCOUNT_LIVES, "never more holds than lives");
    }

    @Test
    void reservationsOnDifferentAccountsAllSucceed() throws Exception {
        List<Fixture> accounts = new ArrayList<>();
        List<Call> calls = new ArrayList<>();
        for (int i = 0; i < DISTINCT_ACCOUNTS; i++) {
            Fixture account = account(INITIAL_LIVES);
            String attempt = UUID.randomUUID().toString();
            accounts.add(account);
            calls.add(() -> reserve(account, attempt).andReturn().getResponse());
        }

        Run run = ConcurrentReservations.fire(calls, mapper);

        assertEquals(DISTINCT_ACCOUNTS, run.count(201), run.outcomes().toString());
        for (Fixture account : accounts) {
            assertEquals(1, pendingHolds(account));
            assertEquals(1, intColumn(account, "reserved_lives"));
        }
    }

    @Test
    void anExhaustedConnectionPoolIs503ServiceBusyAndTheSameReservationWorksOnceFreed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        List<Connection> taken = new ArrayList<>();
        // Hikari no acepta menos de 250 ms; con el default de 30 s el test esperaria de mas.
        long originalTimeout = HikariPoolTimeout.apply(dataSource, POOL_WAIT_MILLIS);
        try {
            takeEveryConnection(taken);

            reserve(account, attempt)
                    .andExpect(status().isServiceUnavailable())
                    .andExpect(header().string("Retry-After", "2"))
                    .andExpect(jsonPath("$.error").value("SERVICE_BUSY"))
                    .andExpect(jsonPath("$.code").value("SERVICE_UNAVAILABLE"))
                    .andExpect(jsonPath("$.params.retryAfterSeconds").value(2));
        } finally {
            try {
                closeAll(taken);
            } finally {
                HikariPoolTimeout.apply(dataSource, originalTimeout);
            }
        }

        assertEquals(0, holdCount(account));
        reserve(account, attempt).andExpect(status().isCreated());
        assertEquals(1, holdCount(account));
        assertEquals(1, intColumn(account, "reserved_lives"));
    }

    /** Pide conexiones hasta que el pool contesta lo mismo que le contestaria a un pedido. */
    private void takeEveryConnection(List<Connection> taken) throws SQLException {
        while (true) {
            try {
                taken.add(dataSource.getConnection());
            } catch (SQLTransientConnectionException exhausted) {
                assertFalse(taken.isEmpty(), "the pool never handed out a connection");
                return;
            }
        }
    }

    /** Cierra todas aunque alguna falle, asi el pool vuelve entero para el resto del contexto. */
    private static void closeAll(List<Connection> connections) throws SQLException {
        SQLException first = null;
        for (Connection connection : connections) {
            try {
                connection.close();
            } catch (SQLException failure) {
                if (first == null) {
                    first = failure;
                } else {
                    first.addSuppressed(failure);
                }
            }
        }
        if (first != null) {
            throw first;
        }
    }

    private int pendingHolds(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ? "
                + "AND status = 'PENDING'", Integer.class, account.id().toString());
    }

    /** Toma el lock de la fila de la cuenta y lo suelta cuando el test lo pide. */
    private void holdAccountLock(Fixture account, CountDownLatch locked, CountDownLatch release) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            try (PreparedStatement lock = connection.prepareStatement(
                    "SELECT id FROM student_accounts WHERE id = ? FOR UPDATE")) {
                lock.setString(1, account.id().toString());
                lock.executeQuery().close();
                locked.countDown();
                release.await(WAIT_SECONDS, TimeUnit.SECONDS);
            } finally {
                connection.rollback();
            }
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
