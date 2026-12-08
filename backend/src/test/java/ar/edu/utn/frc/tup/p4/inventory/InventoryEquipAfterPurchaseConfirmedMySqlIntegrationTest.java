package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItem;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * An item is equipped only once the coin hold of its order is COMMITTED, against real MySQL 8.
 * Market credits the item before it asks to confirm the hold, so for a moment the item exists
 * and its purchase is not paid: that item must not be equipped, because the reservation of a
 * challenge only takes equipped items. The rule is on here; the test properties turn it off
 * for every other test, which equip items without building a hold for each one.
 */
@TestPropertySource(properties = {
        "app.inventory.writer.enabled=true",
        "app.inventory.equip.require-confirmed-purchase=true",
        "spring.kafka.listener.auto-startup=false"
})
class InventoryEquipAfterPurchaseConfirmedMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String USER = "equip-test";

    @Autowired
    private InventoryItemTransactionService equipment;
    @Autowired
    private InventoryItemService items;
    @Autowired
    private CoinHoldRepository holds;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id IN"
                + " (SELECT id FROM coin_holds WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", id);
    }

    @Test
    @DisplayName("un item con el hold PENDING no se equipa y con el hold COMMITTED si")
    void anItemIsEquippedOnlyOnceItsHoldIsCommitted() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        UUID hold = insertHold(account, order);
        UUID item = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), order);

        EquipSelectionResult before = select(account, item);
        assertThat(before.equipped()).isEmpty();
        assertThat(before.rejected())
                .containsExactly(new RejectedItem(item, ItemRejectionReason.PURCHASE_NOT_CONFIRMED));

        commit(account, hold);

        EquipSelectionResult after = select(account, item);
        assertThat(after.rejected()).isEmpty();
        assertThat(after.equipped()).extracting(EquipSelectionItem::itemInstanceId).containsExactly(item);
    }

    @Test
    @DisplayName("un item con el hold liberado no se equipa")
    void anItemWhoseHoldWasReleasedIsNotEquipped() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        UUID hold = insertHold(account, order);
        UUID item = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), order);
        release(account, hold);

        EquipSelectionResult result = select(account, item);

        assertThat(result.equipped()).isEmpty();
        assertThat(result.rejected())
                .containsExactly(new RejectedItem(item, ItemRejectionReason.PURCHASE_NOT_CONFIRMED));
    }

    @Test
    @DisplayName("un item de una orden sin hold no se equipa")
    void anItemOfAnOrderWithoutAHoldIsNotEquipped() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(),
                UUID.randomUUID().toString());

        EquipSelectionResult result = select(account, item);

        assertThat(result.equipped()).isEmpty();
        assertThat(result.rejected())
                .containsExactly(new RejectedItem(item, ItemRejectionReason.PURCHASE_NOT_CONFIRMED));
    }

    @Test
    @DisplayName("un item equipado cuyo hold deja de estar COMMITTED se puede desequipar por HTTP")
    void anUnpaidEquippedItemCanStillBeUnequipped() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        UUID hold = insertHold(account, order);
        UUID item = InventoryItemFixtures.createAvailable(transactionTemplate, items, account.key(), order);
        commit(account, hold);
        assertThat(select(account, item).equipped()).extracting(EquipSelectionItem::itemInstanceId).containsExactly(item);
        // El hold vuelve a PENDING en la base: es el caso de un item que ya estaba equipado cuando se activo la regla.
        jdbcTemplate.update("UPDATE coin_holds SET status = 'PENDING' WHERE id = ?", hold.toString());

        EquipSelectionResult result = equipment.replaceEquippedSelection(account.key().studentId(),
                account.key().courseCohortId(), List.of());

        assertThat(result.unequipped()).containsExactly(item);
    }

    @Test
    @DisplayName("a time-based item starts its clock on first equip, copies it to audit mirror, and never pauses on unequip or re-equip")
    void timeBasedItemActivatesClockOnFirstEquipAndNeverPauses() {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        String order = UUID.randomUUID().toString();
        UUID hold = insertHold(account, order);
        UUID item = InventoryItemFixtures.createAvailableTimeBased(transactionTemplate, items, account.key(), order, 60);

        // Before equip: expires_datetime is NULL in both tables
        Map<String, Object> itemBefore = jdbcTemplate.queryForMap(
                "SELECT status, expires_datetime, duration_minutes FROM inventory_items WHERE id = ?", item.toString());
        assertEquals("AVAILABLE", itemBefore.get("status"));
        assertEquals(60, ((Number) itemBefore.get("duration_minutes")).intValue());
        assertNull(itemBefore.get("expires_datetime"), "expires_datetime must be NULL before first equip");

        Map<String, Object> auditBefore = jdbcTemplate.queryForMap(
                "SELECT expires_datetime, duration_minutes FROM inventory_items_audit WHERE id = ?", item.toString());
        assertEquals(60, ((Number) auditBefore.get("duration_minutes")).intValue());
        assertNull(auditBefore.get("expires_datetime"), "audit row on insert must have expires_datetime NULL");

        // Commit purchase so item can be equipped
        commit(account, hold);

        // First equip: activates countdown
        EquipSelectionResult equipResult = select(account, item);
        assertThat(equipResult.equipped()).extracting(EquipSelectionItem::itemInstanceId).containsExactly(item);

        Map<String, Object> itemAfterFirstEquip = jdbcTemplate.queryForMap(
                "SELECT status, expires_datetime, TIMESTAMPDIFF(MINUTE, created_datetime, expires_datetime) AS minutes_span "
                        + "FROM inventory_items WHERE id = ?", item.toString());
        assertEquals("EQUIPPED", itemAfterFirstEquip.get("status"));
        Object firstExpiry = itemAfterFirstEquip.get("expires_datetime");
        assertNotNull(firstExpiry, "expires_datetime must be set on first equip");

        // Audit mirror on update has the activated expires_datetime
        List<Map<String, Object>> auditRows = jdbcTemplate.queryForList(
                "SELECT expires_datetime FROM inventory_items_audit WHERE id = ? ORDER BY last_updated_datetime ASC",
                item.toString());
        assertTrue(auditRows.size() >= 2, "audit table must have insert and update rows");
        assertNotNull(auditRows.get(auditRows.size() - 1).get("expires_datetime"),
                "latest audit row must have expires_datetime set");

        // Unequip: expires_datetime stays unchanged
        EquipSelectionResult unequipResult = equipment.replaceEquippedSelection(account.key().studentId(),
                account.key().courseCohortId(), List.of());
        assertThat(unequipResult.unequipped()).containsExactly(item);

        Map<String, Object> itemAfterUnequip = jdbcTemplate.queryForMap(
                "SELECT status, expires_datetime FROM inventory_items WHERE id = ?", item.toString());
        assertEquals("AVAILABLE", itemAfterUnequip.get("status"));
        assertEquals(firstExpiry, itemAfterUnequip.get("expires_datetime"),
                "unequip must leave expires_datetime untouched");

        // Re-equip: expires_datetime still stays unchanged (never resets)
        EquipSelectionResult reEquipResult = select(account, item);
        assertThat(reEquipResult.equipped()).extracting(EquipSelectionItem::itemInstanceId).containsExactly(item);

        Map<String, Object> itemAfterReEquip = jdbcTemplate.queryForMap(
                "SELECT status, expires_datetime FROM inventory_items WHERE id = ?", item.toString());
        assertEquals("EQUIPPED", itemAfterReEquip.get("status"));
        assertEquals(firstExpiry, itemAfterReEquip.get("expires_datetime"),
                "re-equip must leave original expires_datetime untouched");
    }

    private EquipSelectionResult select(StudentAccountFixtures.CreatedAccount account, UUID item) {
        return equipment.replaceEquippedSelection(account.key().studentId(), account.key().courseCohortId(),
                List.of(new EquipSelectionItem(item, EquipmentRow.PRACTICAL)));
    }

    private UUID insertHold(StudentAccountFixtures.CreatedAccount account, String order) {
        return transactionTemplate.execute(status -> {
            CoinHoldEntity hold = CoinHoldEntity.create(
                    new HoldOwner(account.accountId(), account.key().studentId(), account.key().courseCohortId()),
                    new HoldOrder(order, HoldOrderType.DIRECT_PURCHASE, new BigDecimal("10.00")),
                    Instant.now().plusSeconds(600), SystemActor.systemUserId());
            holds.insert(hold);
            return hold.getId();
        });
    }

    private void commit(StudentAccountFixtures.CreatedAccount account, UUID hold) {
        transactionTemplate.executeWithoutResult(status -> {
            accountAccess.lockById(account.accountId());
            holds.lockById(hold).orElseThrow().commit(USER);
        });
    }

    private void release(StudentAccountFixtures.CreatedAccount account, UUID hold) {
        transactionTemplate.executeWithoutResult(status -> {
            accountAccess.lockById(account.accountId());
            holds.lockById(hold).orElseThrow().release(HoldReleaseReason.AUCTION_LOST, USER);
        });
    }
}
