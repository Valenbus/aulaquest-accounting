package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What V20261106160147 changes (tpi-accounting#447, PR C), against a real
 * MySQL: the EXPIRED transition, the CONSUMED item with no challenge and the
 * CHECK that keep everything else out.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryExpiryChecksMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String SYSTEM_USER = "00000000-0000-0000-0000-000000000000";
    private static final String CONSUMED_CHECK = "chk_inventory_items_consumed";
    private static final String STATUSES_CHECK = "chk_inventory_item_transitions_statuses";
    private static final String CHARGE_CHECK = "chk_inventory_item_transitions_charge";
    private static final String CHALLENGE_CHECK = "chk_inventory_item_transitions_challenge";

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("a time based item reaches CONSUMED with no challenge, and the audit mirror keeps it")
    void aTimeBasedItemCanBeConsumedWithNoChallenge() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertItem(account, null, null, "60");

        jdbcTemplate.update("UPDATE inventory_items SET status = 'CONSUMED', consumed_datetime = NOW(6) "
                + "WHERE id = ?", item);

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE id = ? AND status = 'CONSUMED' "
                + "AND consumed_challenge_id IS NULL", item));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items_audit WHERE id = ? "
                + "AND status = 'CONSUMED' AND consumed_challenge_id IS NULL", item));
    }

    @Test
    @DisplayName("an item with charges cannot be CONSUMED with no challenge, nor with charges left")
    void anItemWithChargesStillNeedsItsChallenge() {
        UUID account = createAccount(acc -> { }).accountId();
        String exhausted = insertItem(account, "2", "0", null);
        String withCharges = insertItem(account, "2", "1", null);

        DataAccessException noChallenge = assertThrows(DataAccessException.class, () -> jdbcTemplate.update(
                "UPDATE inventory_items SET status = 'CONSUMED' WHERE id = ?", exhausted));
        DataAccessException chargesLeft = assertThrows(DataAccessException.class, () -> jdbcTemplate.update(
                "UPDATE inventory_items SET status = 'CONSUMED', consumed_challenge_id = 'a-1' WHERE id = ?",
                withCharges));

        assertTrue(String.valueOf(noChallenge.getMessage()).contains(CONSUMED_CHECK), noChallenge.getMessage());
        assertTrue(String.valueOf(chargesLeft.getMessage()).contains(CONSUMED_CHECK), chargesLeft.getMessage());
    }

    @Test
    @DisplayName("an item that is not CONSUMED cannot carry a consumed challenge")
    void aNotConsumedItemCannotCarryAConsumedChallenge() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertItem(account, null, null, "60");

        DataAccessException failure = assertThrows(DataAccessException.class, () -> jdbcTemplate.update(
                "UPDATE inventory_items SET consumed_challenge_id = 'a-1' WHERE id = ?", item));

        assertTrue(String.valueOf(failure.getMessage()).contains(CONSUMED_CHECK), failure.getMessage());
    }

    @Test
    @DisplayName("an EXPIRED row from AVAILABLE or EQUIPPED to CONSUMED is accepted and mirrored")
    void anExpiredRowIsAcceptedAndMirrored() {
        UUID account = createAccount(acc -> { }).accountId();
        String available = insertItem(account, null, null, "60");
        String equipped = insertItem(account, null, null, "60");

        String first = insertTransition(account, available, null, "EXPIRED", "AVAILABLE", "CONSUMED", 0, null);
        insertTransition(account, equipped, null, "EXPIRED", "EQUIPPED", "CONSUMED", 0, null);

        assertEquals(2, count("SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ? "
                + "AND transition_type = 'EXPIRED' AND challenge_id IS NULL", account.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions_audit WHERE id = ? "
                + "AND transition_type = 'EXPIRED'", first));
    }

    @Test
    @DisplayName("an item expires only once: a second EXPIRED row for it is a duplicate")
    void anItemExpiresOnlyOnce() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertItem(account, null, null, "60");
        insertTransition(account, item, null, "EXPIRED", "AVAILABLE", "CONSUMED", 0, null);

        assertThrows(DataAccessException.class, () -> insertTransition(account, item, null, "EXPIRED",
                "EQUIPPED", "CONSUMED", 0, null));
    }

    @Test
    @DisplayName("an EXPIRED row that spends a charge or counts uses is rejected")
    void anExpiredRowWithChargesIsRejected() {
        UUID account = createAccount(acc -> { }).accountId();
        String spent = insertItem(account, null, null, "60");
        String counted = insertItem(account, null, null, "60");

        DataAccessException spentFailure = assertThrows(DataAccessException.class, () -> insertTransition(
                account, spent, null, "EXPIRED", "AVAILABLE", "CONSUMED", 1, null));
        DataAccessException countedFailure = assertThrows(DataAccessException.class, () -> insertTransition(
                account, counted, null, "EXPIRED", "AVAILABLE", "CONSUMED", 0, 0));

        assertTrue(String.valueOf(spentFailure.getMessage()).contains(CHARGE_CHECK), spentFailure.getMessage());
        assertTrue(String.valueOf(countedFailure.getMessage()).contains(CHARGE_CHECK),
                countedFailure.getMessage());
    }

    @Test
    @DisplayName("an EXPIRED row with a challenge is rejected")
    void anExpiredRowWithAChallengeIsRejected() {
        UUID account = createAccount(acc -> { }).accountId();
        String item = insertItem(account, null, null, "60");

        DataAccessException failure = assertThrows(DataAccessException.class, () -> insertTransition(account,
                item, "attempt-1", "EXPIRED", "AVAILABLE", "CONSUMED", 0, null));

        assertTrue(String.valueOf(failure.getMessage()).contains(CHALLENGE_CHECK), failure.getMessage());
    }

    @Test
    @DisplayName("an EXPIRED row from RESERVED, or to anything but CONSUMED, is rejected")
    void anExpiredRowOutsideItsPathIsRejected() {
        UUID account = createAccount(acc -> { }).accountId();
        String fromReserved = insertItem(account, null, null, "60");
        String toEquipped = insertItem(account, null, null, "60");

        DataAccessException reserved = assertThrows(DataAccessException.class, () -> insertTransition(account,
                fromReserved, null, "EXPIRED", "RESERVED", "CONSUMED", 0, null));
        DataAccessException notConsumed = assertThrows(DataAccessException.class, () -> insertTransition(account,
                toEquipped, null, "EXPIRED", "AVAILABLE", "EQUIPPED", 0, null));

        assertTrue(String.valueOf(reserved.getMessage()).contains(STATUSES_CHECK), reserved.getMessage());
        assertTrue(String.valueOf(notConsumed.getMessage()).contains(STATUSES_CHECK),
                notConsumed.getMessage());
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

    private String insertTransition(UUID account, String item, String challenge, String type, String from,
                                    String to, int chargeSpent, Integer remainingAfter) {
        String id = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO inventory_item_transitions (id, account_id, item_id, challenge_id, "
                + "transition_type, from_status, to_status, charge_spent, remaining_uses_after, created_user, "
                + "created_datetime, last_updated_user, last_updated_datetime, is_active) "
                + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, '" + SYSTEM_USER + "', NOW(6), '" + SYSTEM_USER
                + "', NOW(6), 1)",
                id, account.toString(), item, challenge, type, from, to, chargeSpent, remainingAfter);
        return id;
    }

    private int count(String sql, Object... args) {
        Integer total = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return total == null ? 0 : total;
    }
}
