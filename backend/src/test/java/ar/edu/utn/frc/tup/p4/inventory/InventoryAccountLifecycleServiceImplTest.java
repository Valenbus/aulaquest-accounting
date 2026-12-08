package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryAccountLifecycleServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransitionServiceImpl;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/**
 * The account-wide inventory changes, built with nothing but the repository: no account port, no
 * outbox and no mapper, which is what lets them work with every inventory flag off.
 */
class InventoryAccountLifecycleServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String CHALLENGE = "chl-1";

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InMemoryItemTransitions transitionRows = new InMemoryItemTransitions();
    private final InventoryAccountLifecycleServiceImpl service = new InventoryAccountLifecycleServiceImpl(
            repository, new InventoryItemTransitionServiceImpl(transitionRows));

    @Test
    void deactivateMovesEquippedAndReservedToAvailableAndMarksEveryItemInactive() {
        InventoryItemEntity equipped = equippedItem(2);
        InventoryItemEntity reserved = reservedItem(2, CHALLENGE);
        InventoryItemEntity idle = available(2);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(equipped, reserved, idle));

        service.deactivateInventoryForAccount(ACCOUNT);

        assertEquals(ItemStatus.AVAILABLE, equipped.getStatus());
        assertEquals(ItemStatus.AVAILABLE, reserved.getStatus());
        assertNull(reserved.getReservedChallengeId());
        assertEquals(ItemStatus.AVAILABLE, idle.getStatus());
        assertTrue(List.of(equipped, reserved, idle).stream().noneMatch(InventoryItemEntity::isActive));
    }

    @Test
    void deactivateRecordsAReleasedRowOnlyForTheReservedItem() {
        InventoryItemEntity equipped = equippedItem(2);
        InventoryItemEntity reserved = reservedItem(2, CHALLENGE);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(equipped, reserved, available(2)));

        service.deactivateInventoryForAccount(ACCOUNT);

        assertEquals(1, transitionRows.rows().size());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RELEASED, row.getTransitionType());
        assertEquals(reserved.getId(), row.getItemId());
        assertEquals(CHALLENGE, row.getChallengeId());
        assertEquals(ItemStatus.AVAILABLE, row.getToStatus());
        assertEquals(false, row.isChargeSpent());
    }

    @Test
    void deactivateRecordsEachReservedItemWithItsOwnAttempt() {
        InventoryItemEntity firstReserved = reservedItem(2, "chl-A");
        InventoryItemEntity secondReserved = reservedItem(2, "chl-B");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(firstReserved, secondReserved));

        service.deactivateInventoryForAccount(ACCOUNT);

        assertEquals(2, transitionRows.rows().size());
        assertEquals("chl-A", rowOf(firstReserved).getChallengeId());
        assertEquals("chl-B", rowOf(secondReserved).getChallengeId());
    }

    @Test
    void deactivateWithoutReservedItemsRecordsNothing() {
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(equippedItem(2), available(2)));

        service.deactivateInventoryForAccount(ACCOUNT);

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void reactivateRecordsNothing() {
        InventoryItemEntity item = available(2);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        service.reactivateInventoryForAccount(ACCOUNT);

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void aFailureOfTheRegistryFailsTheDeactivationInsteadOfBeingSwallowed() {
        InventoryItemTransitionRepository failing = mock(InventoryItemTransitionRepository.class);
        when(failing.registerIfAbsent(any())).thenThrow(new IllegalStateException("insert failed"));
        InventoryAccountLifecycleServiceImpl withFailingRegistry = new InventoryAccountLifecycleServiceImpl(
                repository, new InventoryItemTransitionServiceImpl(failing));
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(reservedItem(2, CHALLENGE)));

        assertThrows(IllegalStateException.class, () -> withFailingRegistry.deactivateInventoryForAccount(ACCOUNT));
    }

    private InventoryItemTransitionEntity rowOf(InventoryItemEntity item) {
        return transitionRows.rows().stream()
                .filter(row -> row.getItemId().equals(item.getId()))
                .findFirst()
                .orElseThrow();
    }

    @Test
    void deactivateKeepsTheChargesOfTheItems() {
        InventoryItemEntity equipped = equippedItem(3);

        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(equipped));
        service.deactivateInventoryForAccount(ACCOUNT);

        assertEquals(3, equipped.getRemainingUses());
    }

    @Test
    void reactivateOnlyMarksTheItemsActiveAgain() {
        InventoryItemEntity item = available(2);
        item.markInactive();
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        service.reactivateInventoryForAccount(ACCOUNT);

        assertTrue(item.isActive());
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
    }

    @Test
    void reactivateDoesNotEquipAnythingAgain() {
        InventoryItemEntity item = equippedItem(2);
        item.unequip();
        item.markInactive();
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        service.reactivateInventoryForAccount(ACCOUNT);

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
    }

    @Test
    void deactivateAndReactivateRejectANullAccountId() {
        assertThrows(IllegalArgumentException.class, () -> service.deactivateInventoryForAccount(null));
        assertThrows(IllegalArgumentException.class, () -> service.reactivateInventoryForAccount(null));
        verify(repository, never()).lockByAccountId(any());
    }

    @Test
    void anAccountWithoutItemsChangesNothing() {
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of());

        service.deactivateInventoryForAccount(ACCOUNT);
        service.reactivateInventoryForAccount(ACCOUNT);

        verify(repository, times(2)).lockByAccountId(ACCOUNT);
        verifyNoMoreInteractions(repository);
    }

    private static InventoryItemEntity available(int maxCharges) {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
    }

    private static InventoryItemEntity equippedItem(int maxCharges) {
        InventoryItemEntity item = available(maxCharges);
        item.equip(EquipmentRow.PRACTICAL);
        return item;
    }

    private static InventoryItemEntity reservedItem(int maxCharges, String challengeId) {
        InventoryItemEntity item = equippedItem(maxCharges);
        item.reserve(challengeId);
        return item;
    }
}
