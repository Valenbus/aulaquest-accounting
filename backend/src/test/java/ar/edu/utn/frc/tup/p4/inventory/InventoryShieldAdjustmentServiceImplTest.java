package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryShieldAdjustmentServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransitionService;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The charge of the shield of a rectified attempt: which shield, when it is spent and when it comes back. */
class InventoryShieldAdjustmentServiceImplTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String ATTEMPT = "att-1";
    private static final int REVISION = 2;

    private final InventoryItemTransitionRepository registry = mock(InventoryItemTransitionRepository.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final InventoryItemTransitionService transitions = mock(InventoryItemTransitionService.class);
    private final InventoryShieldAdjustmentServiceImpl service =
            new InventoryShieldAdjustmentServiceImpl(registry, items, transitions);

    // A shield of the given charges that the attempt reserved and the closure kept (back in its row).
    private InventoryItemEntity keptShield(int maxCharges) {
        InventoryItemEntity shield = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, UUID.randomUUID().toString(),
                        maxCharges, null, null, null, null, true));
        shield.equip(EquipmentRow.PRACTICAL);
        shield.reserve(ATTEMPT);
        shield.resolve(ATTEMPT, false, Instant.now());
        when(registry.findResolvedShieldItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(shield.getId()));
        when(items.lockById(shield.getId())).thenReturn(Optional.of(shield));
        return shield;
    }

    @Test
    @DisplayName("Gasta una carga de un escudo libre: queda disponible con una menos y se registra con la revisión")
    void spendsOneChargeOfAFreeShield() {
        InventoryItemEntity shield = keptShield(2);
        shield.unequip();

        int delta = service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION);

        assertEquals(-1, delta);
        assertEquals(1, shield.getRemainingUses());
        assertEquals(ItemStatus.AVAILABLE, shield.getStatus());
        verify(transitions).recordRectificationSpent(shield, ATTEMPT, ItemStatus.AVAILABLE, REVISION);
    }

    @Test
    @DisplayName("La última carga consume el escudo, que recuerda el intento")
    void theLastChargeConsumesTheShield() {
        InventoryItemEntity shield = keptShield(1);
        shield.unequip();

        assertEquals(-1, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));

        assertEquals(ItemStatus.CONSUMED, shield.getStatus());
        assertEquals(ATTEMPT, shield.getConsumedChallengeId());
        verify(transitions).recordRectificationSpent(shield, ATTEMPT, ItemStatus.AVAILABLE, REVISION);
    }

    @Test
    @DisplayName("Un escudo equipado también se puede gastar")
    void anEquippedShieldCanBeSpent() {
        InventoryItemEntity shield = keptShield(2);

        assertEquals(-1, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));
        verify(transitions).recordRectificationSpent(shield, ATTEMPT, ItemStatus.EQUIPPED, REVISION);
    }

    @Test
    @DisplayName("Un escudo reservado por otro intento se gasta y sigue reservado si le quedan cargas")
    void aShieldReservedByAnotherAttemptIsSpentAndStaysReserved() {
        InventoryItemEntity shield = keptShield(2);
        shield.reserve("att-2");

        assertEquals(-1, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));

        assertEquals(ItemStatus.RESERVED, shield.getStatus());
        assertEquals(1, shield.getRemainingUses());
        assertEquals("att-2", shield.getReservedChallengeId());
        verify(transitions).recordRectificationSpent(shield, ATTEMPT, ItemStatus.RESERVED, REVISION);
    }

    @Test
    @DisplayName("La última carga de un escudo reservado por otro intento lo consume y lo saca de esa reserva")
    void theLastChargeOfAShieldReservedByAnotherAttemptConsumesIt() {
        InventoryItemEntity shield = keptShield(1);
        shield.reserve("att-2");

        assertEquals(-1, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));

        assertEquals(ItemStatus.CONSUMED, shield.getStatus());
        assertEquals(ATTEMPT, shield.getConsumedChallengeId());
        verify(transitions).recordRectificationSpent(shield, ATTEMPT, ItemStatus.RESERVED, REVISION);
    }

    @Test
    @DisplayName("Un escudo revocado o sin cargas no se gasta")
    void aShieldThatCannotBeSpentIsLeftAlone() {
        InventoryItemEntity revoked = keptShield(2);
        revoked.revoke();
        assertEquals(0, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));

        InventoryItemEntity consumed = keptShield(1);
        consumed.reserve("att-3");
        consumed.resolve("att-3", true, Instant.now());
        assertEquals(0, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));

        verify(transitions, never()).recordRectificationSpent(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("Sin escudo reservado por el intento no hay nada que gastar")
    void withoutAShieldThereIsNothingToSpend() {
        when(registry.findResolvedShieldItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());

        assertEquals(0, service.spendShieldCharge(ACCOUNT, ATTEMPT, REVISION));
        verify(transitions, never()).recordRectificationSpent(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("Devuelve la carga gastada: un escudo consumido vuelve a disponible")
    void givesBackTheSpentCharge() {
        InventoryItemEntity shield = keptShield(1);
        shield.reserve(ATTEMPT);
        shield.resolve(ATTEMPT, true, Instant.now());
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(shield.getId()));

        int delta = service.restoreShieldCharge(ACCOUNT, ATTEMPT, 3);

        assertEquals(1, delta);
        assertEquals(1, shield.getRemainingUses());
        assertEquals(ItemStatus.AVAILABLE, shield.getStatus());
        verify(transitions).recordRectificationRestored(shield, ATTEMPT, ItemStatus.CONSUMED, 3);
    }

    @Test
    @DisplayName("Un escudo revocado no recupera la carga")
    void aRevokedShieldGetsNothingBack() {
        InventoryItemEntity shield = keptShield(2);
        shield.reserve(ATTEMPT);
        shield.resolve(ATTEMPT, true, Instant.now());
        shield.revoke();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(shield.getId()));

        assertEquals(0, service.restoreShieldCharge(ACCOUNT, ATTEMPT, 3));
        verify(transitions, never()).recordRectificationRestored(any(), any(), any(), anyInt());
    }

    @Test
    @DisplayName("Solo se devuelve la carga de un escudo: otro ítem gastado por el intento no se toca")
    void onlyTheShieldGetsItsChargeBack() {
        InventoryItemEntity shield = keptShield(2);
        UUID booster = UUID.randomUUID();
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(booster));

        assertEquals(0, service.restoreShieldCharge(ACCOUNT, ATTEMPT, 3));
        verify(items, never()).lockById(booster);
        assertEquals(2, shield.getRemainingUses());
    }

    @Test
    @DisplayName("El escudo está gastado si tiene una carga gastada hoy; si no, no")
    void theShieldIsSpentWhileItHasASpentCharge() {
        InventoryItemEntity shield = keptShield(2);
        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(shield.getId()));
        assertTrue(service.isShieldSpent(ACCOUNT, ATTEMPT));

        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of());
        assertFalse(service.isShieldSpent(ACCOUNT, ATTEMPT));

        when(registry.findSpentItemIds(ACCOUNT, ATTEMPT)).thenReturn(List.of(UUID.randomUUID()));
        assertFalse(service.isShieldSpent(ACCOUNT, ATTEMPT));
    }
}
