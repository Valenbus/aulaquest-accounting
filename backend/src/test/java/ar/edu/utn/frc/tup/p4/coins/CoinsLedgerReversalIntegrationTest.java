package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Real H2 atomicity and uniqueness of the reversal service. */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinsLedgerReversalIntegrationTest {

    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-0000000000ff");

    private final CoinsCreditService creditService;
    private final LedgerWriteService writeService;
    private final LedgerReversalService reversalService;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    CoinsLedgerReversalIntegrationTest(CoinsCreditService credit, LedgerWriteService write,
                                       LedgerReversalService reversal,
                                       CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                       CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDoubles,
                                       PlatformTransactionManager manager, DataSource dataSource) {
        this.creditService = credit;
        this.writeService = write;
        this.reversalService = reversal;
        this.accounts = portDoubles;
        this.outbox = outboxDoubles;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void resetDoubles() {
        accounts.clear();
        outbox.reset();
    }

    @Test
    void reversingACreditPersistsTheCompensatingRowAndRestoresTheBalance() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1",
                        new BigDecimal("25.50")).getId());

        CoinsLedgerEntryEntity reversalEntry = transaction.execute(status ->
                reversalService.reverseTransaction(original, ADMIN, ActorRole.ADMIN,
                        "Compra duplicada por error de doble click", null));

        Map<String, Object> row = jdbc.queryForMap(
                "select amount, balance_after, movement_type, reversion_of_id, source_reference_id, "
                        + "performed_by_actor_id, performed_by_actor_role from coins_ledgers where id = ?",
                reversalEntry.getId());
        assertEquals(0, new BigDecimal("-25.50").compareTo((BigDecimal) row.get("amount")));
        assertEquals(0, new BigDecimal("100.00").compareTo((BigDecimal) row.get("balance_after")));
        assertEquals("COINS_REVERSAL", row.get("movement_type"));
        assertEquals(original.toString(), row.get("reversion_of_id").toString());
        assertEquals("challenge-1", row.get("source_reference_id"));
        assertEquals(ADMIN.toString(), row.get("performed_by_actor_id").toString());
        assertEquals("ADMIN", row.get("performed_by_actor_role"));
        assertEquals(0, new BigDecimal("100.00").compareTo(accounts.balanceOf(account)));
        assertEquals(Long.valueOf(2), ledgerCount(account));

        List<OutboxMessage> events = outbox.messages();
        assertEquals(2, events.size());
        assertEquals("MOVEMENT_REVERSED", events.get(1).getEventType());
    }

    @Test
    void debitReversalLeavesAPositiveCompensatingEntryAndRestoresTheBalance() {
        UUID account = seededActiveAccount(new BigDecimal("60.00"));
        UUID original = transaction.execute(status -> writeService.appendDebitEntry(account,
                new BigDecimal("40.00"), CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-7", null).getId());

        transaction.executeWithoutResult(status ->
                reversalService.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "Reintegro por error", null));

        assertEquals(0, new BigDecimal("100.00").compareTo(accounts.balanceOf(account)));
        assertEquals("MOVEMENT_REVERSED", outbox.messages().get(1).getEventType());
    }

    @Test
    void outboxFailureRollsBackTheReversalRowButKeepsTheOriginal() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1",
                        new BigDecimal("25.50")).getId());
        outbox.failOnAppend(true);

        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                reversalService.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "reason", null)));

        outbox.failOnAppend(false);
        assertEquals(Long.valueOf(1), ledgerCount(account));
        assertEquals(1, outbox.messages().size());
    }

    @Test
    void aSecondReversalRequestForTheSameOriginalIsRejected() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-1", account, "challenge-1",
                        new BigDecimal("25.50")).getId());
        transaction.executeWithoutResult(status ->
                reversalService.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "first request", null));

        assertThrows(DuplicateReversalException.class, () -> transaction.executeWithoutResult(status ->
                reversalService.reverseTransaction(original, ADMIN, ActorRole.ADMIN, "second request", null)));
        assertEquals(Long.valueOf(2), ledgerCount(account));
    }

    private UUID seededActiveAccount(BigDecimal balance) {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", "cohort-1", true, balance);
        jdbc.update("insert into student_accounts (id) values (?)", account);
        return account;
    }

    private Long ledgerCount(UUID account) {
        return jdbc.queryForObject("select count(*) from coins_ledgers where account_id = ?", Long.class,
                account);
    }
}
