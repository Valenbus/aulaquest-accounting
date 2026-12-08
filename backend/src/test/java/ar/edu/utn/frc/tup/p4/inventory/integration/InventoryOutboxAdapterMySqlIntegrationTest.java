package ar.edu.utn.frc.tup.p4.inventory.integration;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * The inventory writer with the real outbox adapter
 * ({@code OutboxEventInventoryOutboxAdapter}) over Persona 8's writer,
 * against MySQL. Proves the item row and the outbox row share commit and
 * rollback, and that the row carries the routing data the relay needs.
 */
@TestPropertySource(properties = "app.inventory.writer.enabled=true")
class InventoryOutboxAdapterMySqlIntegrationTest extends AbstractInventoryMySqlIntegrationTest {

    @Autowired
    private InventoryItemService itemService;

    @Test
    @DisplayName("crediting an item commits the item and one routable outbox row together")
    void creditWritesOutboxRowInSameTransaction() {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        UUID accountId = createAccount(student, cohort);

        InventoryItemEntity credited = transactionTemplate.execute(status -> createItemInstance(itemService,
                UUID.randomUUID().toString(),
                new ItemConfirmed(student, cohort, "ord-1", SINGLE_CHARGE_ITEM, "Escudo", "SHIELD",
                        "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE)));

        assertEquals(1, inventoryItemRows(accountId));
        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT aggregate_type, event_type, partition_key, "
                + "published_at, JSON_UNQUOTE(JSON_EXTRACT(payload, '$.course_id')) AS course_id, "
                + "JSON_UNQUOTE(JSON_EXTRACT(payload, '$.source_reference_id')) AS source_ref "
                + "FROM outbox_events WHERE aggregate_id = ?", credited.getId().toString());
        assertEquals("INVENTORY_ITEM", row.get("aggregate_type"));
        assertEquals("ITEM_CREDITED", row.get("event_type"));
        assertEquals(student + ":" + cohort, row.get("partition_key"));
        assertNull(row.get("published_at"));
        assertEquals(cohort, row.get("course_id"));
        assertEquals("ord-1", row.get("source_ref"));
    }

    @Test
    @DisplayName("a failure later in the caller transaction rolls back the item and the outbox row")
    void callerFailureRollsBackEverything() {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        UUID accountId = createAccount(student, cohort);
        AtomicReference<UUID> itemId = new AtomicReference<>();

        assertThrows(IllegalStateException.class, () -> transactionTemplate.executeWithoutResult(status -> {
            InventoryItemEntity credited = createItemInstance(itemService, UUID.randomUUID().toString(),
                    new ItemConfirmed(student, cohort, "ord-2", SINGLE_CHARGE_ITEM, "Escudo", "SHIELD",
                            "ABSORB_FAILURE", 1, "ALL", null, null, null, null, null, BooleanNode.TRUE));
            itemId.set(credited.getId());
            throw new IllegalStateException("a later step of the coordinator fails");
        }));

        assertEquals(0, inventoryItemRows(accountId));
        assertEquals(0, outboxRowsForItem(itemId.get()));
    }
}
