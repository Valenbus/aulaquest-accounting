package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsDebitMetrics;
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
 * A debit runs inside the confirmation transaction. Only a committed debit
 * adds to debited; a refused one adds to rejected at once and leaves debited
 * untouched.
 */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinsDebitMetricsIntegrationTest {

    private static final BigDecimal AMOUNT = new BigDecimal("40.00");

    private final LedgerWriteService ledgerWriter;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final SimpleMeterRegistry registry;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    CoinsDebitMetricsIntegrationTest(LedgerWriteService writer,
                                     CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                     CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDoubles,
                                     SimpleMeterRegistry meterRegistry, PlatformTransactionManager manager,
                                     DataSource dataSource) {
        this.ledgerWriter = writer;
        this.accounts = portDoubles;
        this.outbox = outboxDoubles;
        this.registry = meterRegistry;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    /** The ledger has a foreign key to the account row. */
    private UUID seededAccount(BigDecimal balanceAfterDebit) {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", "cohort-1", true, balanceAfterDebit);
        jdbc.update("insert into student_accounts (id) values (?)", account);
        return account;
    }

    @BeforeEach
    void reset() {
        accounts.clear();
        outbox.reset();
        registry.clear();
    }

    private double count(String result, String movementType) {
        Counter counter = registry.find(CoinsDebitMetrics.DEBIT).tag("result", result)
                .tag("movement_type", movementType).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    void aCommittedDirectPurchaseDebitCountsOnce() {
        UUID account = seededAccount(new BigDecimal("60.00"));

        transaction.executeWithoutResult(status -> ledgerWriter.appendDebitEntry(account, AMOUNT,
                CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-1", "purchase"));

        assertEquals(1, count("debited", "direct_purchase_debit"));
        assertEquals(0, count("debited", "auction_win_debit"));
        assertEquals(0, count("rejected", "direct_purchase_debit"));
    }

    @Test
    void aCommittedAuctionWinDebitCountsInItsOwnSeries() {
        UUID account = seededAccount(new BigDecimal("60.00"));

        transaction.executeWithoutResult(status -> ledgerWriter.appendDebitEntry(account, AMOUNT,
                CoinDebitType.AUCTION_WIN_DEBIT, "order-2", "auction"));

        assertEquals(1, count("debited", "auction_win_debit"));
        assertEquals(0, count("debited", "direct_purchase_debit"));
    }

    @Test
    void aDebitThatLeavesTheBalanceNegativeCountsAsRejectedNotAsDebited() {
        UUID account = seededAccount(new BigDecimal("-1.00"));

        assertThrows(NegativeBalanceDebitException.class, () -> transaction.executeWithoutResult(status ->
                ledgerWriter.appendDebitEntry(account, AMOUNT, CoinDebitType.DIRECT_PURCHASE_DEBIT,
                        "order-3", "purchase")));

        assertEquals(1, count("rejected", "direct_purchase_debit"));
        assertEquals(0, count("debited", "direct_purchase_debit"));
    }

    @Test
    void aDebitRolledBackByALaterFailureIsNotCounted() {
        UUID account = seededAccount(new BigDecimal("60.00"));

        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            ledgerWriter.appendDebitEntry(account, AMOUNT, CoinDebitType.DIRECT_PURCHASE_DEBIT,
                    "order-4", "purchase");
            throw new IllegalStateException("a later step failed");
        }));

        assertEquals(0, count("debited", "direct_purchase_debit"));
    }
}
