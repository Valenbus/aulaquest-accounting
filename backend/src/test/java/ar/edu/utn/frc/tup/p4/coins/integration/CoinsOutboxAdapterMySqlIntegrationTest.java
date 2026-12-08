package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * G2: the coins writer with the real outbox adapter over Persona 8's writer, against
 * MySQL. Proves the ledger entry, the balance and the outbox row share commit and
 * rollback, and that the row carries the routing data the relay needs.
 */
@TestPropertySource(properties = "app.coins.writer.enabled=true")
class CoinsOutboxAdapterMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    @Autowired
    private CoinsCreditService creditService;

    @Autowired
    private LedgerWriteService writeService;

    @Autowired
    private CoinsAccountPort accountPort;

    @Test
    @DisplayName("a challenge credit commits balance, ledger entry and one routable outbox row together")
    void creditWritesOutboxRowInSameTransaction() {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        UUID accountId = createAccount(student, cohort);
        String challengeId = UUID.randomUUID().toString();

        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), accountId, challengeId, new BigDecimal("30.00")));

        assertEquals(0, new BigDecimal("30.00").compareTo(persistedBalance(accountId)));
        assertEquals(1, ledgerRows(accountId));
        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT aggregate_type, event_type, partition_key, "
                + "published_at, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.course_id')) AS course_id, "
                + "JSON_UNQUOTE(JSON_EXTRACT(payload, '$.source_reference_id')) AS source_ref, "
                + "CAST(JSON_EXTRACT(payload, '$.total_balance') AS DECIMAL(12,2)) AS total_balance "
                + "FROM outbox_events WHERE aggregate_id = ?", accountId.toString());
        assertEquals("COINS_LEDGER", row.get("aggregate_type"));
        assertEquals("BALANCE_CREDITED", row.get("event_type"));
        assertEquals(student + ":" + cohort, row.get("partition_key"));
        assertNull(row.get("published_at"));
        assertEquals(cohort, row.get("course_id"));
        assertEquals(challengeId, row.get("source_ref"));
        assertEquals(0, new BigDecimal("30.00").compareTo((BigDecimal) row.get("total_balance")));
    }

    @Test
    @DisplayName("a failure later in the caller transaction rolls back balance, entry and outbox row")
    void callerFailureRollsBackEverything() {
        UUID accountId = createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            creditService.applyChallengeCredit(UUID.randomUUID().toString(), accountId,
                    UUID.randomUUID().toString(), new BigDecimal("30.00"));
            throw new IllegalStateException("a later step of the coordinator fails");
        }));

        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(accountId)));
        assertEquals(0, ledgerRows(accountId));
        assertEquals(0, outboxRows(accountId));
    }

    @Test
    @DisplayName("a confirmed debit is published as BALANCE_DEBITED without debiting again")
    void debitIsPublishedAsBalanceDebited() {
        UUID accountId = createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());

        transactionTemplate.executeWithoutResult(status -> {
            // Stands in for Persona 4's confirmHold, which debits before calling the writer.
            CoinsAccountHandle account = accountPort.lockById(accountId);
            entityOf(account).setTotalBalance(new BigDecimal("60.00"));
            accountPort.saveLocked(account);
            writeService.appendDebitEntry(accountId, new BigDecimal("40.00"), CoinDebitType.AUCTION_WIN_DEBIT,
                    UUID.randomUUID().toString(), null);
        });

        assertEquals(0, new BigDecimal("60.00").compareTo(persistedBalance(accountId)));
        assertEquals("BALANCE_DEBITED", jdbcTemplate.queryForObject(
                "SELECT event_type FROM outbox_events WHERE aggregate_id = ?", String.class, accountId.toString()));
    }
}
