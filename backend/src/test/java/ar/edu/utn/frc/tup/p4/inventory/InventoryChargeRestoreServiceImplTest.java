package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryChargeRestoreServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Giving back the charges of a reversed attempt: which items, in what state, and what is left behind. */
class InventoryChargeRestoreServiceImplTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACTOR = UUID.fromString("5d2d7f3a-1f0e-4b53-9d0b-2f6a1d8b7c11");
    private static final String ATTEMPT = "att-1";

    private final InventoryItemTransitionRepository registry = mock(InventoryItemTransitionRepository.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final InventoryItemTransitionService transitions = mock(InventoryItemTransitionService.class);
    private final InventoryChargeRestoreServiceImpl service =
            new InventoryChargeRestoreServiceImpl(registry, items, transitions, new AuditLogger());

    private static InventoryItemEntity consumedItem() {
        InventoryItemEntity item = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Booster", "BOOST_COINS", "BOOST_COINS", ApplicableChallengeScope.ALL, "ord-1", 1, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve(ATTEMPT);
        item.resolve(ATTEMPT, true, Instant.now());
        return item;
    }

    @Test
    void aConsumedItemGetsItsChargeBackIsRecordedAndAudited() {
        InventoryItemEntity item = consumedItem();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(item.getId()));
        when(items.lockById(item.getId())).thenReturn(Optional.of(item));

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            int restored = service.restoreChargesForChallenge(ACCOUNT, ATTEMPT, ACTOR, ActorRole.PROFESSOR);

            assertEquals(1, restored);
            Map<String, String> fields = AuditLogCapture.fields(audit.lines("ITEM_CHARGE_RESTORED").get(0));
            assertEquals("PROFESSOR", fields.get("role"));
            assertEquals(ACTOR.toString(), fields.get("actor"));
            assertEquals(item.getId().toString(), fields.get("itemInstanceId"));
            assertEquals("1", fields.get("remainingUses"));
        }
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        // The row is written after the change and knows the status the item had before.
        verify(transitions).recordRestored(item, ATTEMPT, ItemStatus.CONSUMED);
    }

    @Test
    void aRevokedItemIsSkippedAndTheRestKeepsGoing() {
        InventoryItemEntity revoked = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Booster", "BOOST_COINS", "BOOST_COINS", ApplicableChallengeScope.ALL, "ord-2", 2, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
        revoked.revoke();
        InventoryItemEntity consumed = consumedItem();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(revoked.getId(), consumed.getId()));
        when(items.lockById(revoked.getId())).thenReturn(Optional.of(revoked));
        when(items.lockById(consumed.getId())).thenReturn(Optional.of(consumed));

        int restored = service.restoreChargesForChallenge(ACCOUNT, ATTEMPT, ACTOR, ActorRole.ADMIN);

        assertEquals(1, restored, "only the consumed item gets its charge back");
        assertEquals(ItemStatus.REVOKED, revoked.getStatus());
        verify(transitions, never()).recordRestored(eq(revoked), any(), any());
        verify(transitions).recordRestored(consumed, ATTEMPT, ItemStatus.CONSUMED);
    }

    @Test
    void nothingSpentMeansNothingRestored() {
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());

        assertEquals(0, service.restoreChargesForChallenge(ACCOUNT, ATTEMPT, ACTOR, ActorRole.PROFESSOR));
        verify(transitions, never()).recordRestored(any(), any(), any());
    }

    @Test
    void anItemOfTheRegistryThatIsMissingIsABrokenRowOfOurs() {
        UUID missing = UUID.randomUUID();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(missing));
        when(items.lockById(missing)).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class,
                () -> service.restoreChargesForChallenge(ACCOUNT, ATTEMPT, ACTOR, ActorRole.PROFESSOR));
    }

    @Test
    void theRegistryAnswersWhichItemsSpentAndWhichGotTheirChargeBack() {
        UUID item = UUID.randomUUID();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(item));
        when(registry.findRestoredItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());
        when(registry.findRestoredItemIds(ACCOUNT, "att-2")).thenReturn(List.of(item));

        assertEquals(List.of(item), service.findSpentChargeItemIds(ACCOUNT, ATTEMPT));
        assertEquals(false, service.anyChargeRestored(ACCOUNT, ATTEMPT));
        assertEquals(true, service.anyChargeRestored(ACCOUNT, "att-2"));
    }
}
