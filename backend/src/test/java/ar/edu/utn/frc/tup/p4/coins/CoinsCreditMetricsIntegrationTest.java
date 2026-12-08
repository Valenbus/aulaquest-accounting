package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsCreditMetrics;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.CoinsWriteIntegrationConfiguration;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A credit runs inside the liquidation transaction. If a later step fails the
 * whole transaction rolls back and the message is retried, so the credit must
 * not be counted: only a committed credit adds to credited.
 */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinsCreditMetricsIntegrationTest {

    private final CoinsCreditService creditService;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final SimpleMeterRegistry registry;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    CoinsCreditMetricsIntegrationTest(CoinsCreditService credit,
                                      CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                      CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDoubles,
                                      SimpleMeterRegistry meterRegistry, PlatformTransactionManager manager,
                                      DataSource dataSource) {
        this.creditService = credit;
        this.accounts = portDoubles;
        this.outbox = outboxDoubles;
        this.registry = meterRegistry;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** The ledger has a foreign key to the account row. */
    private UUID seededAccount() {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", "cohort-1", true, new BigDecimal("100.00"));
        jdbc.update("insert into student_accounts (id) values (?)", account);
        return account;
    }

    @BeforeEach
    void reset() {
        accounts.clear();
        outbox.reset();
        registry.clear();
    }

    private double credited() {
        Counter counter = registry.find(CoinsCreditMetrics.CREDIT).tag("result", "credited").counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void aCreditRolledBackByALaterFailureIsNotCountedButTheRetryIs() {
        UUID account = seededAccount();

        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            creditService.applyChallengeCredit("evt-1", account, "challenge-1", new BigDecimal("25.50"));
            // The lives or the items fail after the credit: everything rolls back.
            throw new IllegalStateException("lives step failed");
        }));
        assertEquals(0, credited());

        transaction.executeWithoutResult(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1", new BigDecimal("25.50")));
        assertEquals(1, credited());
    }

    @Test
    void aCreditIsNotCountedUntilItsTransactionCommits() {
        UUID account = seededAccount();

        transaction.executeWithoutResult(status -> {
            creditService.applyChallengeCredit("evt-1", account, "challenge-1", new BigDecimal("25.50"));
            assertEquals(0, credited(), "still inside the transaction");
        });

        assertEquals(1, credited());
    }
}
