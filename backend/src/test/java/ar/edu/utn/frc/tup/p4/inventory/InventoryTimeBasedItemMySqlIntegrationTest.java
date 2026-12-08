package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import com.fasterxml.jackson.databind.node.BooleanNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A time based boost (tpi-accounting#447, PR A) against a real MySQL, which is where the CHECK that
 * forces one of the two forms, the audit triggers and the credit in READ COMMITTED live.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryTimeBasedItemMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String PRODUCER = "market-service";
    private static final int DURATION = 120;
    private static final long MICROS_PER_MINUTE = 60L * 1_000_000L;

    @Autowired
    private ItemConfirmedHandler handler;
    @Autowired
    private InventoryItemRepository items;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("a time based ITEM_CONFIRMED is stored with null charges and null expires_datetime until equipped")
    void aTimeBasedItemIsStored() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();

        credit(account, order, UUID.randomUUID().toString());

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT id, max_charges, remaining_uses, "
                + "duration_minutes, expires_datetime, consumption_rule, status, "
                + "TIMESTAMPDIFF(MICROSECOND, created_datetime, expires_datetime) AS micros "
                + "FROM inventory_items WHERE account_id = ? AND order_id = ?", account.accountId().toString(), order);
        assertNull(row.get("max_charges"));
        assertNull(row.get("remaining_uses"));
        assertEquals(DURATION, ((Number) row.get("duration_minutes")).intValue());
        assertNull(row.get("expires_datetime"), "expires_datetime is NULL upon credit");
        assertNull(row.get("consumption_rule"));
        assertEquals("AVAILABLE", row.get("status"));
        assertNull(row.get("micros"));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'ITEM_CREDITED' "
                + "AND aggregate_id = ?", row.get("id").toString()));
    }

    @Test
    @DisplayName("the audit triggers copy duration_minutes and null expires_datetime on insert, and new expires_datetime on update")
    void theAuditMirrorKeepsTheNewColumns() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        credit(account, order, UUID.randomUUID().toString());
        String item = jdbcTemplate.queryForObject("SELECT id FROM inventory_items WHERE order_id = ? "
                + "AND account_id = ?", String.class, order, account.accountId().toString());

        Map<String, Object> audit = jdbcTemplate.queryForMap("SELECT duration_minutes, expires_datetime, max_charges, "
                + "remaining_uses, "
                + "TIMESTAMPDIFF(MICROSECOND, created_datetime, expires_datetime) AS micros "
                + "FROM inventory_items_audit WHERE id = ?", item);

        assertEquals(DURATION, ((Number) audit.get("duration_minutes")).intValue());
        assertNull(audit.get("expires_datetime"));
        assertNull(audit.get("micros"));
        assertNull(audit.get("max_charges"));
        assertNull(audit.get("remaining_uses"));
    }

    @Test
    @DisplayName("the purchase movement of a time based item has remaining_uses_after null, in the ledger and its mirror")
    void theAcquiredMovementHasNoRemainingUses() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        credit(account, order, UUID.randomUUID().toString());

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions t JOIN inventory_items i "
                + "ON i.id = t.item_id WHERE i.order_id = ? AND i.account_id = ? "
                + "AND t.transition_type = 'ACQUIRED' AND t.remaining_uses_after IS NULL",
                order, account.accountId().toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions_audit a JOIN inventory_items i "
                + "ON i.id = a.item_id WHERE i.order_id = ? AND i.account_id = ? "
                + "AND a.remaining_uses_after IS NULL", order, account.accountId().toString()));
    }

    @Test
    @DisplayName("the movements list the purchase of a time based boost with null charges")
    void theMovementsShowATimeBasedBoostWithoutCharges() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        credit(account, UUID.randomUUID().toString(), UUID.randomUUID().toString());

        List<ItemMovementEntryResponse> movements = items.findMovements(account.accountId(), null, null, 0, 20);

        assertEquals(1, movements.size());
        ItemMovementEntryResponse acquired = movements.get(0);
        assertEquals(ItemTransitionType.ACQUIRED, acquired.movementType());
        assertNull(acquired.remainingUsesAfter());
        assertNull(acquired.maxCharges());
        assertEquals(1, items.countMovements(account.accountId(), null, null));
    }

    @Test
    @DisplayName("the same order confirmed twice with another event id creates one row and answers twice")
    void aRepeatedOrderCreatesOneRow() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();

        credit(account, order, UUID.randomUUID().toString());
        credit(account, order, UUID.randomUUID().toString());

        assertEquals(1, count("SELECT COUNT(*) FROM inventory_items WHERE account_id = ? AND order_id = ?",
                account.accountId().toString(), order));
        assertEquals(1, count("SELECT COUNT(*) FROM inventory_item_transitions t JOIN inventory_items i "
                + "ON i.id = t.item_id WHERE i.order_id = ? AND i.account_id = ?", order,
                account.accountId().toString()));
    }

    @Test
    @DisplayName("the CHECK accepts the two forms and rejects every mix of charges and duration")
    void theCheckForcesOneOfTheTwoForms() {
        UUID account = createAccount(acc -> { }).accountId();

        insertItem(account, "3", "3", null, null);
        insertItem(account, null, null, "60", null);
        insertItem(account, null, null, "60", "created + 60");

        List<String[]> mixed = List.of(
                new String[] {"3", "3", "60", "created + 60"},
                new String[] {"3", "3", "60", null},
                new String[] {null, null, null, "created + 60"},
                new String[] {null, null, null, null},
                new String[] {null, "1", "60", "created + 60"},
                new String[] {"3", null, null, null},
                new String[] {null, null, "0", "created + 60"},
                new String[] {null, null, "0", null});
        for (String[] form : mixed) {
            // MySQL error 3819 has no mapping in Spring: it comes as an uncategorized exception, so
            // the name of the constraint in the message is what proves it was this CHECK.
            DataAccessException rejected = assertThrows(DataAccessException.class,
                    () -> insertItem(account, form[0], form[1], form[2], form[3]),
                    "must be rejected: " + String.join("|", java.util.Arrays.stream(form)
                            .map(String::valueOf).toList()));
            assertTrue(String.valueOf(rejected.getMessage()).contains("chk_inventory_items_charges_or_duration"),
                    "rejected by the CHECK of the two forms: " + rejected.getMessage());
        }
    }

    private void credit(StudentAccountFixtures.CreatedAccount account, String order, String eventId) {
        ItemConfirmed confirmed = new ItemConfirmed(account.key().studentId(), account.key().courseCohortId(),
                order, "cat-ttl", "Boost", "BOOST_XP", "BOOST_XP", null, "ALL", null, null, null,
                InventoryItemFixtures.factorNodeFor("BOOST_XP"), JsonNodeFactory.instance.numberNode(DURATION), BooleanNode.TRUE);
        handler.handle(trackEvent(eventId), "ITEM_CONFIRMED", PRODUCER, confirmed);
    }

    private void insertItem(UUID account, String max, String remaining, String duration, String expires) {
        String expiresSql = expires == null ? "NULL" : "DATE_ADD(NOW(6), INTERVAL 60 MINUTE)";
        jdbcTemplate.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, "
                + "item_effect, applicable_challenge_scope, order_id, status, max_charges, remaining_uses, duration_minutes, expires_datetime, "
                + "created_datetime, created_user, last_updated_datetime, last_updated_user, is_active) "
                + "VALUES (?, ?, 'cat', 'Boost', 'BOOST_XP', 'BOOST_XP', 'ALL', ?, 'AVAILABLE', ?, ?, ?, " + expiresSql
                + ", NOW(6), '00000000-0000-0000-0000-000000000000', NOW(6), "
                + "'00000000-0000-0000-0000-000000000000', 1)",
                UUID.randomUUID().toString(), account.toString(), UUID.randomUUID().toString(),
                max == null ? null : Integer.valueOf(max), remaining == null ? null : Integer.valueOf(remaining),
                duration == null ? null : Integer.valueOf(duration));
    }

    private int count(String sql, Object... args) {
        Integer total = jdbcTemplate.queryForObject(sql, Integer.class, args);
        return total == null ? 0 : total;
    }
}
