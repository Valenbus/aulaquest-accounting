package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipResultPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemEquipRequestedHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Idempotent equip/unequip command handler over persona 8's CommandReplyProcessor:
 * the first delivery writes the result event and saves it as the reply; a duplicate
 * resends that reply with its eventId and never appends it again.
 */
class ItemEquipRequestedHandlerImplTest {

    private static final String EVENT = "evt-1";
    private static final String TYPE = "ITEM_EQUIP_REQUESTED";
    private static final String PRODUCER = "tema-10-roadmap";

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final InventoryItemTransactionService transactionService = mock(InventoryItemTransactionService.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private ItemEquipRequestedHandlerImpl handler;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
        handler = handlerOver(transactionService);
    }

    @Test
    void firstDeliveryWritesTheResultEventAndSavesItAsTheReply() throws Exception {
        UUID itemId = UUID.randomUUID();
        OutboxMessage reply = reply("ITEM_EQUIP_RESULT");
        when(processedEvents.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(transactionService.equipItems(eq(EVENT), any()))
                .thenReturn(new EquipResult(List.of(itemId), List.of(), reply));

        handler.handle(EVENT, TYPE, PRODUCER, new ItemEquipRequested("s", "c", List.of(itemId)), true);

        OutboxMessage appended = appended();
        assertEquals(reply.getEventId(), appended.getEventId());
        assertEquals("ITEM_EQUIP_RESULT", appended.getEventType());
        assertEquals(reply.getAggregateId(), appended.getAggregateId());
        assertEquals(reply.getPartitionKey(), appended.getPartitionKey());
        assertEquals(reply.getPayload(), appended.getPayload());
        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(processedEvents).saveResultPayload(eq(EVENT), saved.capture());
        assertEquals(StoredCommandReply.of(appended), mapper.readValue(saved.getValue(), StoredCommandReply.class));
        verify(transactionManager).commit(any());
    }

    @Test
    void duplicateResendsTheSavedReplyWithItsEventIdWithoutRunningTheService() throws Exception {
        StoredCommandReply stored = new StoredCommandReply(InventoryEventIds.of("ITEM_EQUIP_RESULT", EVENT),
                "ITEM_EQUIP_RESULT", "INVENTORY_ITEM", UUID.randomUUID().toString(), "s:c", "{\"stored\":true}");
        when(processedEvents.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        handler.handle(EVENT, TYPE, PRODUCER, new ItemEquipRequested("s", "c", List.of(UUID.randomUUID())), true);

        verify(transactionService, never()).equipItems(any(), any());
        verify(transactionService, never()).unequipItems(any(), any());
        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
        verify(processedEvents, never()).saveResultPayload(anyString(), anyString());
    }

    @Test
    void unequipRunsTheUnequipTransition() {
        String unequipType = "ITEM_UNEQUIP_REQUESTED";
        when(processedEvents.registerIfAbsent(EVENT, unequipType, PRODUCER)).thenReturn(1);
        when(transactionService.unequipItems(eq(EVENT), any()))
                .thenReturn(new EquipResult(List.of(), List.of(), reply("ITEM_UNEQUIP_RESULT")));

        handler.handle(EVENT, unequipType, PRODUCER, new ItemEquipRequested("s", "c", List.of()), false);

        verify(transactionService, never()).equipItems(any(), any());
        assertEquals("ITEM_UNEQUIP_RESULT", appended().getEventType());
    }

    @Test
    void anInactiveAccountIsATechnicalFailureThatAnswersNothing() {
        when(processedEvents.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(transactionService.equipItems(eq(EVENT), any()))
                .thenThrow(new AccountInactiveException(UUID.randomUUID()));

        assertThrows(AccountInactiveException.class, () -> handler.handle(EVENT, TYPE, PRODUCER,
                new ItemEquipRequested("s", "c", List.of()), true));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verify(outbox, never()).append(any());
        verify(processedEvents, never()).saveResultPayload(anyString(), anyString());
    }

    /**
     * Combined HU40 scenario, over the real transaction service (not the class-level
     * mock): a RESERVED item and an item owned by another account are both rejected in
     * the same unequip request, and a redelivery of the same eventId never runs it again:
     * it resends the saved reply with the eventId of the first delivery.
     */
    @Test
    void aMixedUnequipRequestRejectsReservedAndForeignItemsAndARedeliveryResendsTheSameReply() throws Exception {
        String unequipType = "ITEM_UNEQUIP_REQUESTED";
        InventoryItemRepository repository = mock(InventoryItemRepository.class);
        InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
        ItemEquipRequestedHandlerImpl combinedHandler = handlerOver(new InventoryItemTransactionServiceImpl(
                repository, accountPort, mapper, new InventoryMetrics(new SimpleMeterRegistry()),
                (accountId, orderId) -> InventoryPurchasePort.PurchaseStatus.CONFIRMED,
                java.time.Clock.systemUTC()));

        UUID accountId = UUID.randomUUID();
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(accountId, "student-1", "cohort-1", true);
        when(accountPort.lockByKey("student-1", "cohort-1")).thenReturn(account);
        InventoryItemEntity reservedItem = InventoryItemEntity.create(accountId, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", 1, null, null, null, null, true));
        reservedItem.equip(EquipmentRow.PRACTICAL);
        reservedItem.reserve("chl-1");
        InventoryItemEntity foreignItem = InventoryItemEntity.create(UUID.randomUUID(), "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-2", 1, null, null, null, null, true));
        foreignItem.equip(EquipmentRow.PRACTICAL);
        when(repository.lockById(reservedItem.getId())).thenReturn(Optional.of(reservedItem));
        when(repository.lockById(foreignItem.getId())).thenReturn(Optional.of(foreignItem));
        ItemEquipRequested request = new ItemEquipRequested("student-1", "cohort-1",
                List.of(reservedItem.getId(), foreignItem.getId()));
        when(processedEvents.registerIfAbsent(EVENT, unequipType, PRODUCER)).thenReturn(1);

        combinedHandler.handle(EVENT, unequipType, PRODUCER, request, false);

        OutboxMessage firstDelivery = appended();
        assertEquals(InventoryEventIds.of("ITEM_UNEQUIP_RESULT", EVENT), firstDelivery.getEventId());
        assertEquals(accountId.toString(), firstDelivery.getAggregateId());
        assertEquals("student-1:cohort-1", firstDelivery.getPartitionKey());
        ItemEquipResultPayload result = mapper.readValue(firstDelivery.getPayload(), ItemEquipResultPayload.class);
        assertTrue(result.equipped().isEmpty());
        assertEquals(2, result.rejected().size());
        assertTrue(result.rejected().stream().anyMatch(r -> r.itemInstanceId().equals(reservedItem.getId())
                && r.reason() == ItemRejectionReason.ITEM_NOT_AVAILABLE));
        assertTrue(result.rejected().stream().anyMatch(r -> r.itemInstanceId().equals(foreignItem.getId())
                && r.reason() == ItemRejectionReason.ITEM_NOT_OWNED_BY_STUDENT));
        assertEquals(ItemStatus.RESERVED, reservedItem.getStatus());
        assertEquals(ItemStatus.EQUIPPED, foreignItem.getStatus());

        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(processedEvents).saveResultPayload(eq(EVENT), saved.capture());
        when(processedEvents.registerIfAbsent(EVENT, unequipType, PRODUCER)).thenReturn(0);
        when(processedEvents.findResultPayload(EVENT)).thenReturn(Optional.of(saved.getValue()));
        combinedHandler.handle(EVENT, unequipType, PRODUCER, request, false);

        verify(repository, times(2)).lockById(any());
        verify(outbox, times(1)).append(any());
        verify(outbox).resend(firstDelivery);
        assertEquals(ItemStatus.RESERVED, reservedItem.getStatus());
        assertEquals(ItemStatus.EQUIPPED, foreignItem.getStatus());
    }

    private ItemEquipRequestedHandlerImpl handlerOver(InventoryItemTransactionService service) {
        return new ItemEquipRequestedHandlerImpl(new CommandReplyProcessor(transactionManager, processedEvents,
                outbox, mapper), service);
    }

    private OutboxMessage appended() {
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        return message.getValue();
    }

    private static OutboxMessage reply(String eventType) {
        return new OutboxMessage(InventoryEventIds.of(eventType, EVENT), "INVENTORY_ITEM",
                UUID.randomUUID().toString(), "s:c", eventType, "{\"correlation_id\":\"" + EVENT + "\"}");
    }
}
