package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** Real H2 atomicity of the coins writer: entry and outbox share commit and rollback. */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinsLedgerWriteIntegrationTest {
    private final CoinsCreditService creditService;
    private final LedgerWriteService writeService;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Autowired
    CoinsLedgerWriteIntegrationTest(CoinsCreditService credit, LedgerWriteService write,
                                    CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                    CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDoubles,
                                    PlatformTransactionManager manager, DataSource dataSource) {
        this.creditService = credit;
        this.writeService = write;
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
    void creditPersistsRowUpdatesBalanceAndEmitsOneBalanceCredited() throws Exception {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        transaction.executeWithoutResult(status -> creditService.applyChallengeCredit("evt-1", account,
                "challenge-1", new BigDecimal("25.50")));

        Map<String, Object> row = jdbc.queryForMap(
                "select amount, balance_after, movement_type, source_reference_id from coins_ledgers "
                        + "where account_id = ?", account);
        assertEquals(0, new BigDecimal("25.50").compareTo((BigDecimal) row.get("amount")));
        assertEquals(0, new BigDecimal("125.50").compareTo((BigDecimal) row.get("balance_after")));
        assertEquals("CHALLENGE_CREDIT", row.get("movement_type"));
        assertEquals("challenge-1", row.get("source_reference_id"));
        assertEquals(0, new BigDecimal("125.50").compareTo(accounts.balanceOf(account)));

        List<OutboxMessage> events = outbox.messages();
        assertEquals(1, events.size());
        assertEquals("BALANCE_CREDITED", events.get(0).getEventType());
        assertEquals("student-1:cohort-1", events.get(0).getPartitionKey());
        JsonNode payload = mapper.readTree(events.get(0).getPayload());
        assertEquals(0, new BigDecimal("25.50").compareTo(payload.get("amount").decimalValue()));
        assertEquals(0, new BigDecimal("125.50").compareTo(payload.get("total_balance").decimalValue()));
        assertEquals("cohort-1", payload.get("course_id").asText());
        assertFalse(payload.has("balance_after"));
        assertFalse(payload.has("course_cohort_id"));
    }

    @Test
    void outboxFailureRollsBackTheLedgerWrite() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        outbox.failOnAppend(true);
        assertThrows(IllegalStateException.class,
                () -> transaction.executeWithoutResult(status -> creditService.applyChallengeCredit("evt-1", account,
                        "challenge-1", new BigDecimal("25.50"))));
        outbox.failOnAppend(false);
        assertEquals(Long.valueOf(0), ledgerCount(account));
        assertEquals(0, outbox.messages().size());
    }

    @Test
    void debitRecordsTheConfirmedDeductionWithoutDoubleCharging() {
        UUID account = seededActiveAccount(new BigDecimal("60.00"));
        transaction.executeWithoutResult(status -> writeService.appendDebitEntry(account,
                new BigDecimal("40.00"), CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-7", null));

        Map<String, Object> row = jdbc.queryForMap(
                "select amount, balance_after, movement_type, source_reference_id from coins_ledgers "
                        + "where account_id = ?", account);
        assertEquals(0, new BigDecimal("-40.00").compareTo((BigDecimal) row.get("amount")));
        assertEquals(0, new BigDecimal("60.00").compareTo((BigDecimal) row.get("balance_after")));
        assertEquals("DIRECT_PURCHASE_DEBIT", row.get("movement_type"));
        assertEquals("order-7", row.get("source_reference_id"));
        assertEquals("BALANCE_DEBITED", outbox.messages().get(0).getEventType());
    }

    @Test
    void debitThatLeavesNegativeBalanceIsRejectedWithoutWriting() {
        UUID account = seededActiveAccount(new BigDecimal("-5.00"));
        assertThrows(NegativeBalanceDebitException.class,
                () -> transaction.executeWithoutResult(status -> writeService.appendDebitEntry(account,
                        new BigDecimal("40.00"), CoinDebitType.DIRECT_PURCHASE_DEBIT, "order-7", null)));
        assertEquals(Long.valueOf(0), ledgerCount(account));
        assertEquals(0, outbox.messages().size());
    }

    @Test
    void writerOutsideATransactionFailsExplicitly() {
        UUID account = seededActiveAccount(new BigDecimal("0.00"));
        LedgerEntryDraft draft = new LedgerEntryDraft(UUID.randomUUID(), account, new BigDecimal("25.50"),
                new BigDecimal("25.50"), CoinMovementType.CHALLENGE_CREDIT, "challenge-1", null, null, null,
                null, "system", null);
        assertThrows(IllegalStateException.class, () -> writeService.recordEntry(draft));
        assertEquals(Long.valueOf(0), ledgerCount(account));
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
