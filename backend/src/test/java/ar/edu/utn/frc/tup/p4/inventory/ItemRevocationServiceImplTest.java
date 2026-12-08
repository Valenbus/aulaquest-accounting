package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRevokeRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemRevocationServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Revocation of the item of an order: what is taken back, what is left alone, and the answer. */
class ItemRevocationServiceImplTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";
    private static final String ORDER = "11111111-1111-4111-8111-111111111111";
    private static final String EVENT = "22222222-2222-4222-8222-222222222222";
    private static final String PRODUCER = "market-service";

    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final RevokedOrderRepository revokedOrders = mock(RevokedOrderRepository.class);
    private final InventoryItemTransitionService transitions = mock(InventoryItemTransitionService.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final ItemRevocationServiceImpl service = new ItemRevocationServiceImpl(accountPort, items,
            revokedOrders, mapper, new AuditLogger(), new InventoryMetrics(meters), transitions);

    @Test
    @DisplayName("an available item becomes REVOKED and the answer is ITEM_REVOKED with one item")
    void anAvailableItemIsRevoked() throws Exception {
        InventoryItemEntity item = available();
        knownAccountWith(item);

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals(ItemStatus.REVOKED, item.getStatus());
        verify(transitions).recordRevoked(item, ItemStatus.AVAILABLE);
        assertEquals("ITEM_REVOKED", answer.getEventType());
        assertEquals(1, payload(answer).get("revoked_item_count").asInt());
        assertEquals(ORDER, payload(answer).get("order_id").asText());
        assertEquals(EVENT, payload(answer).get("correlation_id").asText());
        assertEquals(STUDENT + ":" + COHORT, answer.getPartitionKey());
        verify(revokedOrders, never()).registerIfAbsent(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("an equipped item is revoked too")
    void anEquippedItemIsRevoked() {
        InventoryItemEntity item = available();
        item.equip(EquipmentRow.PRACTICAL);
        knownAccountWith(item);

        service.revoke(EVENT, PRODUCER, request());

        assertEquals(ItemStatus.REVOKED, item.getStatus());
        verify(transitions).recordRevoked(item, ItemStatus.EQUIPPED);
    }

    @Test
    @DisplayName("an order without item is recorded as revoked and the answer has zero items")
    void anOrderWithoutItemIsRecorded() throws Exception {
        knownAccountWith(null);

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals("ITEM_REVOKED", answer.getEventType());
        assertEquals(0, payload(answer).get("revoked_item_count").asInt());
        verify(revokedOrders).registerIfAbsent(ACCOUNT, ORDER, "PURCHASE_NOT_COMPLETED", EVENT);
    }

    @Test
    @DisplayName("a revoke reason longer than 64 characters is truncated before it is recorded")
    void aLongRevokeReasonIsTruncatedTo64() throws Exception {
        knownAccountWith(null);
        ItemRevokeRequested request = new ItemRevokeRequested(EVENT, ORDER, STUDENT, COHORT, "R".repeat(65));

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request);

        assertEquals("ITEM_REVOKED", answer.getEventType());
        assertEquals(0, payload(answer).get("revoked_item_count").asInt());
        verify(revokedOrders).registerIfAbsent(ACCOUNT, ORDER, "R".repeat(64), EVENT);
    }

    @Test
    @DisplayName("an account that does not exist has nothing to revoke: zero items, nothing recorded")
    void anUnknownAccountHasNothingToRevoke() throws Exception {
        when(accountPort.findOptionalByKey(STUDENT, COHORT)).thenReturn(Optional.empty());

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals(0, payload(answer).get("revoked_item_count").asInt());
        verify(accountPort, never()).lockByKey(anyString(), anyString());
        verify(revokedOrders, never()).registerIfAbsent(any(), anyString(), anyString(), anyString());
    }

    @Test
    @DisplayName("an item that is already REVOKED answers zero items and changes nothing")
    void aRevokedItemIsAnsweredWithZero() throws Exception {
        InventoryItemEntity item = available();
        item.revoke();
        knownAccountWith(item);

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals("ITEM_REVOKED", answer.getEventType());
        assertEquals(0, payload(answer).get("revoked_item_count").asInt());
        assertEquals(ItemStatus.REVOKED, item.getStatus());
    }

    @Test
    @DisplayName("a consumed item is not revoked: ITEM_REVOKE_FAILED with ITEM_ALREADY_CONSUMED")
    void aConsumedItemIsNotRevoked() throws Exception {
        InventoryItemEntity item = available();
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("challenge-1");
        item.resolve("challenge-1", true, Instant.now());
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        item.reserve("challenge-2");
        item.resolve("challenge-2", true, Instant.now());
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        knownAccountWith(item);

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals("ITEM_REVOKE_FAILED", answer.getEventType());
        assertEquals("ITEM_ALREADY_CONSUMED", payload(answer).get("reason").asText());
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
    }

    @Test
    @DisplayName("a reserved item is not revoked: ITEM_REVOKE_FAILED with ITEM_RESERVED")
    void aReservedItemIsNotRevoked() throws Exception {
        InventoryItemEntity item = available();
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("challenge-1");
        knownAccountWith(item);

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, request());

        assertEquals("ITEM_REVOKE_FAILED", answer.getEventType());
        assertEquals("ITEM_RESERVED", payload(answer).get("reason").asText());
        assertEquals(ItemStatus.RESERVED, item.getStatus());
    }

    @Test
    @DisplayName("without correlation_id the answer is correlated with the eventId of the command")
    void theEventIdIsTheCorrelationWhenThereIsNone() throws Exception {
        knownAccountWith(null);
        ItemRevokeRequested withoutCorrelation = new ItemRevokeRequested(null, ORDER, STUDENT, COHORT,
                "PURCHASE_NOT_COMPLETED");

        OutboxMessage answer = service.revoke(EVENT, PRODUCER, withoutCorrelation);

        assertEquals(EVENT, payload(answer).get("correlation_id").asText());
        assertTrue(answer.getEventId() != null && !answer.getEventId().isBlank());
    }

    @Test
    @DisplayName("an item that is taken back counts as revoked, once")
    void aRevokedItemIsCountedOnce() {
        knownAccountWith(available());

        service.revoke(EVENT, PRODUCER, request());

        assertCounted("revoked", 1, 1);
    }

    @Test
    @DisplayName("an order without item, an unknown account and an item that was already revoked count as nothing")
    void whenThereIsNothingToTakeBackItCountsAsNothing() {
        when(accountPort.findOptionalByKey(STUDENT, COHORT)).thenReturn(Optional.empty());
        service.revoke(EVENT, PRODUCER, request());
        assertCounted("nothing", 1, 1);

        InventoryItemEntity revoked = available();
        revoked.revoke();
        knownAccountWith(revoked);
        service.revoke(EVENT, PRODUCER, request());
        assertCounted("nothing", 2, 2);
    }

    @Test
    @DisplayName("a reserved item counts as reserved and a consumed one as consumed, and neither is taken back")
    void aFailedRevocationCountsByWhyItFailed() {
        InventoryItemEntity reserved = available();
        reserved.equip(EquipmentRow.PRACTICAL);
        reserved.reserve("chl-1");
        knownAccountWith(reserved);
        service.revoke(EVENT, PRODUCER, request());
        assertCounted("reserved", 1, 1);
        assertEquals(ItemStatus.RESERVED, reserved.getStatus());

        InventoryItemEntity consumed = available();
        consumed.equip(EquipmentRow.PRACTICAL);
        consumed.reserve("chl-2");
        consumed.resolve("chl-2", true, Instant.now());
        consumed.reserve("chl-3");
        consumed.resolve("chl-3", true, Instant.now());
        knownAccountWith(consumed);
        service.revoke(EVENT, PRODUCER, request());
        assertCounted("consumed", 1, 2);
        assertEquals(ItemStatus.CONSUMED, consumed.getStatus());
    }

    private void assertCounted(String result, int inThatSeries, int inTotal) {
        assertEquals(inThatSeries, meters.get(InventoryMetrics.REVOCATION).tag("result", result).counter().count());
        double total = 0;
        for (String each : new String[] {"revoked", "nothing", "reserved", "consumed"}) {
            total += meters.get(InventoryMetrics.REVOCATION).tag("result", each).counter().count();
        }
        assertEquals(inTotal, total, "every request counts exactly once");
    }

    private void knownAccountWith(InventoryItemEntity item) {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.findOptionalByKey(STUDENT, COHORT)).thenReturn(Optional.of(account));
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        when(items.lockByAccountIdAndOrderId(ACCOUNT, ORDER)).thenReturn(Optional.ofNullable(item));
    }

    private JsonNode payload(OutboxMessage answer) throws Exception {
        return mapper.readTree(answer.getPayload());
    }

    private static ItemRevokeRequested request() {
        return new ItemRevokeRequested(EVENT, ORDER, STUDENT, COHORT, "PURCHASE_NOT_COMPLETED");
    }

    private static InventoryItemEntity available() {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, ORDER, 2, null, null, null, null, true));
    }
}
