package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * A redelivered equip/unequip command against real MySQL 8. It used to append its result
 * again with the same eventId: the UNIQUE of outbox_events rejected it and the redelivery
 * ended in the DLT. Now it resends the saved reply through OutboxEventPort.resend, which
 * re-arms the row that was already published.
 */
@TestPropertySource(properties = "app.inventory.writer.enabled=true")
class ItemEquipRedeliveryMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String UNEQUIP_REQUESTED = "ITEM_UNEQUIP_REQUESTED";
    private static final String ROADMAP = "tema-10-roadmap-service";

    @Autowired
    private ItemConfirmedHandler itemConfirmed;
    @Autowired
    private ItemEquipRequestedHandler itemEquip;

    @Override
    protected void deleteDomainData(UUID accountId) {
        String id = accountId.toString();
        // The equip and unequip results carry the account id as their aggregate.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id = ?", id);
        jdbcTemplate.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM inventory_items WHERE account_id = ?)", id);
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", id);
        jdbcTemplate.update("DELETE FROM inventory_items WHERE account_id = ?", id);
    }

    @Test
    void aRedeliveredCommandReArmsItsPublishedReplyInsteadOfFailing() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String eventId = trackEvent(UUID.randomUUID().toString());
        ItemEquipRequested request = new ItemEquipRequested(account.key().studentId(),
                account.key().courseCohortId(), List.of(item));
        String replyId = InventoryEventIds.of("ITEM_UNEQUIP_RESULT", eventId);

        itemEquip.handle(eventId, UNEQUIP_REQUESTED, ROADMAP, request, false);
        String firstPayload = replyRow(replyId).get("payload").toString();
        // What the relay does once the broker confirms the publication.
        jdbcTemplate.update("UPDATE outbox_events SET published_at = NOW(6) WHERE event_id = ?", replyId);

        itemEquip.handle(eventId, UNEQUIP_REQUESTED, ROADMAP, request, false);

        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_id = ?",
                Integer.class, replyId)).isEqualTo(1);
        Map<String, Object> row = replyRow(replyId);
        assertThat(row.get("published_at")).isNull();
        assertThat(row.get("payload").toString()).isEqualTo(firstPayload).contains(item.toString());
        assertThat(jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                item.toString())).isEqualTo("AVAILABLE");
        // result_payload is a JSON column: MySQL normalizes its spacing, so it is read as JSON.
        JsonNode saved = new MappersConfig().objectMapper().readTree(jdbcTemplate.queryForObject(
                "SELECT result_payload FROM processed_events WHERE event_id = ?", String.class, eventId));
        assertThat(saved.get("event_id").asText()).isEqualTo(replyId);
        assertThat(saved.get("aggregate_type").asText()).isEqualTo("INVENTORY_ITEM");
    }

    private Map<String, Object> replyRow(String replyId) {
        return jdbcTemplate.queryForMap("SELECT payload, published_at FROM outbox_events WHERE event_id = ?",
                replyId);
    }
}
