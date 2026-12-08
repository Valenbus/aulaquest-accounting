package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The collective goal debits against real MySQL 8: the ENUM of coins_ledgers and
 * of its audit mirror must accept both types, so the trigger copies the entry and
 * the transaction commits. H2 cannot prove this: its CHECK is not the MySQL ENUM.
 */
@TestPropertySource(properties = "app.coins.writer.enabled=true")
class CoinsCollectiveDebitMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    @Autowired
    private LedgerWriteService writeService;

    @Autowired
    private CoinsAccountPort accountPort;

    @Test
    @DisplayName("a met goal is stored as COLLECTIVE_PURCHASE_DEBIT, mirrored in audit and published")
    void collectivePurchaseDebitIsStoredMirroredAndPublished() {
        assertDebitIsStoredMirroredAndPublished(CoinDebitType.COLLECTIVE_PURCHASE_DEBIT);
    }

    @Test
    @DisplayName("a failed goal is stored as COLLECTIVE_FORFEIT_DEBIT, mirrored in audit and published")
    void collectiveForfeitDebitIsStoredMirroredAndPublished() {
        assertDebitIsStoredMirroredAndPublished(CoinDebitType.COLLECTIVE_FORFEIT_DEBIT);
    }

    private void assertDebitIsStoredMirroredAndPublished(CoinDebitType type) {
        UUID accountId = createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        String goal = UUID.randomUUID().toString();
        String movement = type.toMovementType().name();

        transactionTemplate.executeWithoutResult(status -> {
            // Stands in for the batch charge, which deducts before calling the writer.
            CoinsAccountHandle account = accountPort.lockById(accountId);
            entityOf(account).setTotalBalance(new BigDecimal("60.00"));
            accountPort.saveLocked(account);
            writeService.appendDebitEntry(accountId, new BigDecimal("40.00"), type, goal, null);
        });

        Map<String, Object> entry = jdbcTemplate.queryForMap("SELECT id, amount, movement_type, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        List<Map<String, Object>> mirror = jdbcTemplate.queryForList("SELECT movement_type, amount "
                + "FROM coins_ledgers_audit WHERE id = ?", entry.get("id"));
        Map<String, Object> event = jdbcTemplate.queryForMap("SELECT event_type, "
                + "JSON_UNQUOTE(JSON_EXTRACT(payload, '$.movement_type')) AS movement_type "
                + "FROM outbox_events WHERE aggregate_id = ?", accountId.toString());
        assertAll(
                () -> assertEquals(movement, entry.get("movement_type")),
                () -> assertEquals(goal, entry.get("source_reference_id")),
                () -> assertEquals(0, new BigDecimal("-40.00").compareTo((BigDecimal) entry.get("amount"))),
                () -> assertEquals(1, mirror.size()),
                () -> assertEquals(movement, mirror.get(0).get("movement_type")),
                () -> assertEquals(0, new BigDecimal("-40.00").compareTo((BigDecimal) mirror.get(0).get("amount"))),
                () -> assertEquals("BALANCE_DEBITED", event.get("event_type")),
                () -> assertEquals(movement, event.get("movement_type")),
                () -> assertEquals(0, new BigDecimal("60.00").compareTo(persistedBalance(accountId))));
    }
}
