package ar.edu.utn.frc.tup.p4.inventory.integration;

import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;

import java.util.UUID;

/**
 * Inventory-specific piece of the shared MySQL fixture: cleans up
 * {@code inventory_items} (and the outbox rows keyed to them) before the
 * account itself is deleted, and the placeholder catalog item id the tests
 * credit against.
 */
abstract class AbstractInventoryMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    protected static final String SINGLE_CHARGE_ITEM = "ITEM-PLACEHOLDER-1";

    @Override
    protected void deleteDomainData(UUID accountId) {
        InventoryItemFixtures.deleteItemsOf(jdbcTemplate, accountId);
    }

    protected int inventoryItemRows(UUID accountId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE account_id = ?",
                Integer.class, accountId.toString());
    }

    protected int outboxRowsForItem(UUID itemInstanceId) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, itemInstanceId.toString());
    }
}
