package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemConfirmedHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Idempotent ITEM_CONFIRMED handler: first delivery runs, duplicate is discarded. */
@ExtendWith(MockitoExtension.class)
class ItemConfirmedHandlerImplTest {

    private static final String EVENT = "evt-1";
    private static final String TYPE = "ITEM_CONFIRMED";
    private static final String PRODUCER = "tema-09-mercado";
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-0000000000a1");

    private final ProcessedEventRepository idempotency = mock(ProcessedEventRepository.class);
    private final InventoryItemService itemService = mock(InventoryItemService.class);
    private final ItemConfirmedHandlerImpl handler =
            new ItemConfirmedHandlerImpl(idempotency, itemService, new AuditLogger());

    @Test
    void firstDeliveryDelegatesToTheService() {
        ItemConfirmed confirmed = confirmed();
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(itemService.creditItem(EVENT, confirmed)).thenReturn(result(credited(), ItemCreditResult.Outcome.CREDITED));

        handler.handle(EVENT, TYPE, PRODUCER, confirmed);

        verify(itemService).creditItem(EVENT, confirmed);
    }

    @Test
    void duplicateIsDiscardedWithoutRunningTheService() {
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(0);

        handler.handle(EVENT, TYPE, PRODUCER, confirmed());

        verify(itemService, never()).creditItem(any(), any());
    }

    @Test
    void aCreditedItemLeavesOneAuditLineWithTheProducerTheOrderAndTheCatalogItem() {
        ItemConfirmed confirmed = confirmed();
        InventoryItemEntity item = credited();
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(itemService.creditItem(EVENT, confirmed)).thenReturn(result(item, ItemCreditResult.Outcome.CREDITED));

        List<String> logged = capture(() -> handler.handle(EVENT, TYPE, PRODUCER, confirmed));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals(PRODUCER, fields.get("actor"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals("ord-7", fields.get("reference"));
        assertEquals(EVENT, fields.get("eventId"));
        assertEquals(item.getId().toString(), fields.get("itemInstanceId"));
        assertEquals("cat-42", fields.get("catalogItemId"));
    }

    @Test
    void aDuplicateLeavesNoAuditLine() {
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(0);

        List<String> logged = capture(() -> handler.handle(EVENT, TYPE, PRODUCER, confirmed()));

        assertTrue(logged.isEmpty());
    }

    @Test
    void aCreditThatFailsLeavesNoAuditLine() {
        ItemConfirmed confirmed = confirmed();
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(itemService.creditItem(EVENT, confirmed)).thenThrow(new AccountInactiveException(ACCOUNT));

        List<String> logged = capture(() -> assertThrows(AccountInactiveException.class,
                () -> handler.handle(EVENT, TYPE, PRODUCER, confirmed)));

        assertTrue(logged.isEmpty());
    }

    @Test
    void aRepeatedOrderLeavesOneDuplicateAuditLine() {
        ItemConfirmed confirmed = confirmed();
        InventoryItemEntity item = credited();
        when(idempotency.registerIfAbsent(EVENT, TYPE, PRODUCER)).thenReturn(1);
        when(itemService.creditItem(EVENT, confirmed))
                .thenReturn(result(item, ItemCreditResult.Outcome.DUPLICATE));

        List<String> logged = capture(() -> handler.handle(EVENT, TYPE, PRODUCER, confirmed));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("DUPLICATE", fields.get("result"));
        assertEquals("ord-7", fields.get("reference"));
        assertEquals(item.getId().toString(), fields.get("itemInstanceId"));
    }

    private static ItemCreditResult result(InventoryItemEntity item, ItemCreditResult.Outcome outcome) {
        return new ItemCreditResult(item, outcome);
    }

    private static List<String> capture(Runnable action) {
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            action.run();
            return captured.lines("ITEM_CREDITED");
        }
    }

    private static ItemConfirmed confirmed() {
        return new ItemConfirmed("s", "c", "ord-7", "cat-42", "Escudo", "SHIELD", "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE);
    }

    private static InventoryItemEntity credited() {
        return InventoryItemEntity.create(ACCOUNT, "test", new ItemSnapshot("cat-42", "Escudo", "SHIELD",
                "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-7", 2, null, null, null, null, true));
    }
}
