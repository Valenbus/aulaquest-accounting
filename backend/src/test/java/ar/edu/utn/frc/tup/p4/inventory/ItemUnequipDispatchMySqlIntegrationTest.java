package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemEquipRequestedHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventDispatcher;
import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.StudentAccountFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Roadmap's {@code ITEM_UNEQUIP_REQUESTED} through the common dispatcher against real MySQL 8,
 * exactly as the Kafka listener hands it over (without a broker): the envelope is validated, routed
 * to {@code ItemEquipInboundHandler}, and the item goes back to AVAILABLE. Until now unequipping was
 * only covered by unit tests of the handler.
 * <p>The item is bought and equipped through {@link InventoryItemFixtures}, so the test starts from
 * the real EQUIPPED state.
 */
@TestPropertySource(properties = "app.inventory.writer.enabled=true")
class ItemUnequipDispatchMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {

    private static final String ACCOUNTING_EVENTS = "accounting.events";
    private static final String UNEQUIP_REQUESTED = "ITEM_UNEQUIP_REQUESTED";
    private static final String UNEQUIP_RESULT = "ITEM_UNEQUIP_RESULT";

    @Autowired
    private InboundEventDispatcher dispatcher;
    @Autowired
    private ItemConfirmedHandler itemConfirmed;
    @Autowired
    private ItemEquipRequestedHandler itemEquip;
    @Autowired
    private ObjectMapper mapper;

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
    void anUnequipRequestFromTheDispatcherReturnsTheItemToAvailable() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String eventId = trackEvent(UUID.randomUUID().toString());

        boolean handled = unequip(account, eventId, item);

        assertThat(handled).isTrue();
        assertThat(statusOf(item)).isEqualTo("AVAILABLE");
        JsonNode reply = replyOf(eventId);
        assertThat(reply.get("correlation_id").asText()).isEqualTo(eventId);
        assertThat(reply.get("equipped")).extracting(JsonNode::asText).containsExactly(item.toString());
        assertThat(reply.get("rejected")).isEmpty();
        assertThat(jdbcTemplate.queryForObject("SELECT event_type FROM outbox_events WHERE event_id = ?",
                String.class, replyId(eventId))).isEqualTo(UNEQUIP_RESULT);
        assertThat(jdbcTemplate.queryForObject("SELECT source_service FROM processed_events WHERE event_id = ?",
                String.class, eventId)).isEqualTo(InventoryItemFixtures.ROADMAP_PRODUCER);
    }

    @Test
    void theSameUnequipRequestDeliveredTwiceChangesNothingAndKeepsOneReply() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        String eventId = trackEvent(UUID.randomUUID().toString());

        unequip(account, eventId, item);
        String firstReply = replyOf(eventId).toString();
        unequip(account, eventId, item);

        assertThat(statusOf(item)).isEqualTo("AVAILABLE");
        assertThat(jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_id = ?",
                Integer.class, replyId(eventId))).isEqualTo(1);
        assertThat(replyOf(eventId).toString()).isEqualTo(firstReply);
    }

    @Test
    void anItemThatIsNotEquippedIsRejectedInTheReplyAndKeepsItsState() throws Exception {
        StudentAccountFixtures.CreatedAccount account = createAccount(acc -> { });
        UUID item = InventoryItemFixtures.buyAndEquipItem(itemConfirmed, itemEquip, jdbcTemplate, account,
                this::trackEvent);
        unequip(account, trackEvent(UUID.randomUUID().toString()), item);
        String secondEvent = trackEvent(UUID.randomUUID().toString());

        unequip(account, secondEvent, item);

        assertThat(statusOf(item)).isEqualTo("AVAILABLE");
        JsonNode reply = replyOf(secondEvent);
        assertThat(reply.get("equipped")).isEmpty();
        assertThat(reply.get("rejected")).hasSize(1);
        assertThat(reply.get("rejected").get(0).get("item_instance_id").asText()).isEqualTo(item.toString());
        assertThat(reply.get("rejected").get(0).get("reason").asText()).isEqualTo("ITEM_NOT_AVAILABLE");
    }

    private boolean unequip(StudentAccountFixtures.CreatedAccount account, String eventId, UUID item) {
        String studentId = account.key().studentId();
        String courseId = account.key().courseCohortId();
        return dispatcher.dispatch(ACCOUNTING_EVENTS, studentId + ":" + courseId, """
                {"event_id": "%s", "event_type": "%s", "event_version": 1, "timestamp": "2026-10-08T12:00:00Z",
                 "producer": "%s", "payload": {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"]}}
                """.formatted(eventId, UNEQUIP_REQUESTED, InventoryItemFixtures.ROADMAP_PRODUCER, studentId,
                courseId, item), TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private static String replyId(String eventId) {
        return InventoryEventIds.of(UNEQUIP_RESULT, eventId);
    }

    private JsonNode replyOf(String eventId) throws Exception {
        return mapper.readTree(jdbcTemplate.queryForObject("SELECT payload FROM outbox_events WHERE event_id = ?",
                String.class, replyId(eventId)));
    }

    private String statusOf(UUID item) {
        return jdbcTemplate.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }
}
