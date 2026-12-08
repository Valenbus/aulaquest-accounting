package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The two CHECK that V20261106133859 recreates (tpi-accounting#447, PR B),
 * against a real MySQL: a time based item that ends leaves RESERVED for
 * CONSUMED with a RESOLVED row that has no charge spent and no
 * remaining_uses_after, and nothing else gets through by accident of a NULL.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryTimeBasedConsumedMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";
    private static final String CHARGE_CHECK = "chk_inventory_item_transitions_charge";
    private static final String CONSUMED_CHECK = "chk_inventory_items_consumed";

    @Autowired
    private InventoryItemTransitionRepository transitions;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("a time based item reaches CONSUMED with no charges, and the audit mirror keeps it")
    void aTimeBasedItemCanBeConsumed() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertItem(account, null, null, "60");

        consume(item, "attempt-1");

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED' "
                + "AND remaining_uses IS NULL AND consumed_challenge_id = 'attempt-1'", item));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items_audit WHERE id = ? AND status = 'CONSUMED' "
                + "AND duration_minutes = 60 AND remaining_uses IS NULL", item));
    }

    @Test
    @DisplayName("an item with charges reaches CONSUMED only at zero remaining uses")
    void anItemWithChargesIsConsumedOnlyAtZero() {
        UUID account = createAccount(acc -> { }).accountId();
        String withCharges = insertItem(account, "3", "3", null);
        String exhausted = insertItem(account, "3", "0", null);

        DataAccessException rejected = assertThrows(DataAccessException.class, () -> consume(withCharges, "a-1"));
        assertTrue(String.valueOf(rejected.getMessage()).contains(CONSUMED_CHECK), rejected.getMessage());
        consume(exhausted, "a-2");

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED'",
                exhausted));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'AVAILABLE'",
                withCharges));
    }

    @Test
    @DisplayName("a RESOLVED row to CONSUMED is accepted for a time based item and for a spent last charge")
    void theTransitionCheckAcceptsTheTimeBasedCaseAndTheOldOne() {
        UUID account = createAccount(acc -> { }).accountId();

        insertTransition(account, insertItem(account, null, null, "60"), "a-1", "RESOLVED", "CONSUMED", 0, null);
        insertTransition(account, insertItem(account, "1", "0", null), "a-2", "RESOLVED", "CONSUMED", 1, 0);
        insertTransition(account, insertItem(account, null, null, "60"), "a-3", "RESOLVED", "EQUIPPED", 0, null);
        insertTransition(account, insertItem(account, "2", "1", null), "a-4", "RESOLVED", "EQUIPPED", 1, 1);

        assertEquals(4, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ?",
                account.toString()));
    }

    @Test
    @DisplayName("the transition check rejects a CONSUMED that is neither a spent last charge nor a time based end")
    void theTransitionCheckRejectsTheRest() {
        UUID account = createAccount(acc -> { }).accountId();
        List<Object[]> rejected = List.of(
                // charge spent but no count of uses left: it used to pass as UNKNOWN
                new Object[] {"RESOLVED", "CONSUMED", 1, null},
                // an item with charges that ends without spending one
                new Object[] {"RESOLVED", "CONSUMED", 0, 0},
                // a spent charge that leaves charges, ending in CONSUMED
                new Object[] {"RESOLVED", "CONSUMED", 1, 2},
                // a spent charge without a count of uses left, not ending
                new Object[] {"RESOLVED", "EQUIPPED", 1, null});
        int attempt = 0;
        for (Object[] row : rejected) {
            String item = insertItem(account, "2", "2", null);
            String challenge = "r-" + attempt++;
            DataAccessException failure = assertThrows(DataAccessException.class,
                    () -> insertTransition(account, item, challenge, (String) row[0], (String) row[1],
                            (Integer) row[2], (Integer) row[3]),
                    "must be rejected: " + java.util.Arrays.toString(row));
            assertTrue(String.valueOf(failure.getMessage()).contains(CHARGE_CHECK), failure.getMessage());
        }
    }

    @Test
    @DisplayName("a reversal does not give a charge back to a time based item: it spent none")
    void theRegistryOfSpentChargesDoesNotListATimeBasedItem() {
        UUID account = createAccount(acc -> { }).accountId();
        String timeBased = insertItem(account, null, null, "60");
        String charged = insertItem(account, "1", "0", null);
        insertTransition(account, timeBased, "attempt-9", "RESOLVED", "CONSUMED", 0, null);
        insertTransition(account, charged, "attempt-9", "RESOLVED", "CONSUMED", 1, 0);

        List<UUID> spent = transactionTemplate.execute(
                status -> transitions.findSpentItemIds(account, "attempt-9"));

        assertEquals(List.of(UUID.fromString(charged)), spent, "only the item that spent a charge is restored");
        assertEquals(List.of(UUID.fromString(charged)), transactionTemplate.execute(
                status -> transitions.findClosureSpentItemIds(account, "attempt-9")));
    }

    private void consume(String item, String challenge) {
        jdbcTemplate.update("UPDATE inventory_items SET status = 'CONSUMED', consumed_challenge_id = ?, "
                + "consumed_datetime = NOW(6) WHERE id = ?", challenge, item);
    }

    private String insertItem(UUID account, String max, String remaining, String duration) {
        String id = UUID.randomUUID().toString();
        String expires = duration == null ? "NULL" : "DATE_ADD(NOW(6), INTERVAL 60 MINUTE)";
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, "
                + "item_effect, applicable_challenge_scope, order_id, status, max_charges, remaining_uses, duration_minutes, expires_datetime, "
                + "created_datetime, created_user, last_updated_datetime, last_updated_user, is_active) "
                + "VALUES (?, ?, 'cat', 'Boost', 'BOOST_XP', 'BOOST_XP', 'ALL', ?, 'AVAILABLE', ?, ?, ?, " + expires
                + ", NOW(6), '" + SYSTEM_USER + "', NOW(6), '" + SYSTEM_USER + "', 1)",
                id, account.toString(), UUID.randomUUID().toString(),
                max == null ? null : Integer.valueOf(max), remaining == null ? null : Integer.valueOf(remaining),
                duration == null ? null : Integer.valueOf(duration));
        return id;
    }

    private void insertTransition(UUID account, String item, String challenge, String type, String to,
                                  int chargeSpent, Integer remainingAfter) {
        jdbcTemplate.update("INSERT INTO inventory_item_transitions (id, account_id, item_id, challenge_id, "
                + "transition_type, from_status, to_status, charge_spent, remaining_uses_after, created_user, "
                + "created_datetime, last_updated_user, last_updated_datetime, is_active) "
                + "VALUES (?, ?, ?, ?, ?, 'RESERVED', ?, ?, ?, '" + SYSTEM_USER + "', NOW(6), '" + SYSTEM_USER
                + "', NOW(6), 1)",
                UUID.randomUUID().toString(), account.toString(), item, challenge, type, to, chargeSpent,
                remainingAfter);
    }

    private int count(String sql, Object... args) {
        Integer total = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return total == null ? 0 : total;
    }
}
