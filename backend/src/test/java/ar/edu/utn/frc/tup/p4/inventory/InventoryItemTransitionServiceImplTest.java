package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransitionServiceImpl;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.slf4j.event.Level;

/** What the registry service hands to the repository, and what it lets through. */
class InventoryItemTransitionServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String CHALLENGE = "chl-1";

    private final InventoryItemTransitionRepository repository = mock(InventoryItemTransitionRepository.class);
    private final InventoryItemTransitionServiceImpl service = new InventoryItemTransitionServiceImpl(repository);

    @Test
    void eachMethodHandsOneRowOfItsKindToTheRepository() {
        InventoryItemEntity reserved = reserved(2);
        service.recordReserved(reserved, CHALLENGE);
        InventoryItemEntity released = reserved(2);
        released.release();
        service.recordReleased(released, CHALLENGE);
        InventoryItemEntity resolved = reserved(2);
        resolved.resolve(CHALLENGE, true, Instant.now());
        service.recordResolved(resolved, CHALLENGE, true);

        ArgumentCaptor<InventoryItemTransitionEntity> rows = ArgumentCaptor.forClass(InventoryItemTransitionEntity.class);
        verify(repository, times(3)).registerIfAbsent(rows.capture());
        assertEquals(ItemTransitionType.RESERVED, rows.getAllValues().get(0).getTransitionType());
        assertEquals(ItemTransitionType.RELEASED, rows.getAllValues().get(1).getTransitionType());
        assertEquals(ItemTransitionType.RESOLVED, rows.getAllValues().get(2).getTransitionType());
    }

    @Test
    void theChargeSpentFlagOnlyTravelsWithAResolution() {
        InventoryItemEntity resolved = reserved(2);
        resolved.resolve(CHALLENGE, true, Instant.now());
        InventoryItemEntity kept = reserved(2);
        kept.resolve(CHALLENGE, false, Instant.now());

        service.recordResolved(resolved, CHALLENGE, true);
        service.recordResolved(kept, CHALLENGE, false);

        ArgumentCaptor<InventoryItemTransitionEntity> rows = ArgumentCaptor.forClass(InventoryItemTransitionEntity.class);
        verify(repository, times(2)).registerIfAbsent(rows.capture());
        assertTrue(rows.getAllValues().get(0).isChargeSpent());
        assertFalse(rows.getAllValues().get(1).isChargeSpent());
    }

    @Test
    void everyRowGetsItsOwnIdentifier() {
        InventoryItemEntity item = reserved(2);

        service.recordReserved(item, CHALLENGE);
        service.recordReserved(item, "chl-2");

        ArgumentCaptor<InventoryItemTransitionEntity> rows = ArgumentCaptor.forClass(InventoryItemTransitionEntity.class);
        verify(repository, times(2)).registerIfAbsent(rows.capture());
        assertFalse(rows.getAllValues().get(0).getId().equals(rows.getAllValues().get(1).getId()));
    }

    @Test
    void recordingTheSameTransitionTwiceWritesOneRowAndDoesNotFail() {
        InMemoryItemTransitions rows = new InMemoryItemTransitions();
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(rows);
        InventoryItemEntity item = reserved(2);

        real.recordReserved(item, CHALLENGE);
        real.recordReserved(item, CHALLENGE);

        assertEquals(1, rows.rows().size());
    }

    @Test
    void theSameItemInAnotherAttemptOrOfAnotherKindIsAnotherRow() {
        InMemoryItemTransitions rows = new InMemoryItemTransitions();
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(rows);
        InventoryItemEntity item = reserved(2);

        real.recordReserved(item, CHALLENGE);
        real.recordReserved(item, "chl-2");
        item.release();
        real.recordReleased(item, CHALLENGE);

        assertEquals(3, rows.rows().size());
        assertEquals(ItemStatus.AVAILABLE, rows.rows().get(2).getToStatus());
    }

    @Test
    void aFailureOfTheRepositoryReachesTheCallerSoTheTransactionRollsBack() {
        InventoryItemEntity item = reserved(2);
        when(repository.registerIfAbsent(any())).thenThrow(new IllegalStateException("insert failed"));

        assertThrows(IllegalStateException.class, () -> service.recordReserved(item, CHALLENGE));
    }

    @Test
    void anInvalidAttemptOrAMissingItemWritesNothing() {
        InventoryItemEntity item = reserved(2);

        assertThrows(IllegalArgumentException.class, () -> service.recordReserved(item, " "));
        assertThrows(IllegalArgumentException.class, () -> service.recordReleased(item, null));
        assertThrows(IllegalArgumentException.class, () -> service.recordResolved(null, CHALLENGE, false));

        verifyNoInteractions(repository);
    }

    @Test
    void aSpentChargeThatCollidesWithARecordedResolutionIsReportedAsCritical() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, true, Instant.now());
        real.recordResolved(item, CHALLENGE, true);

        try (LogCapture captured = LogCapture.start(InventoryItemTransitionServiceImpl.class, Level.ERROR)) {
            real.recordResolved(item, CHALLENGE, true);

            assertEquals(1, captured.messages().size());
            assertTrue(captured.messages().get(0).startsWith("CRITICAL:"));
            assertTrue(captured.messages().get(0).contains(item.getId().toString()));
        }
    }

    @Test
    void aRepeatedReservationOrReleaseIsNotAnError() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(3);
        real.recordReserved(item, CHALLENGE);
        item.release();
        real.recordReleased(item, CHALLENGE);

        try (LogCapture captured = LogCapture.start(InventoryItemTransitionServiceImpl.class, Level.ERROR)) {
            real.recordReserved(item, CHALLENGE);
            real.recordReleased(item, CHALLENGE);

            assertTrue(captured.messages().isEmpty());
        }
    }

    @Test
    void aResolutionWithoutASpentChargeThatRepeatsIsNotAnError() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, false, Instant.now());
        real.recordResolved(item, CHALLENGE, false);

        try (LogCapture captured = LogCapture.start(InventoryItemTransitionServiceImpl.class, Level.ERROR)) {
            real.recordResolved(item, CHALLENGE, false);

            assertTrue(captured.messages().isEmpty());
        }
    }

    private static InventoryItemEntity reserved(int maxCharges) {
        InventoryItemEntity item = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve(CHALLENGE);
        return item;
    }

    @Test
    void aRestoredChargeIsRecordedOnceAndAColissionRollsEverythingBack() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(1);
        item.resolve(CHALLENGE, true, Instant.now());
        item.restoreCharge();

        real.recordRestored(item, CHALLENGE, ItemStatus.CONSUMED);

        try (LogCapture captured = LogCapture.start(InventoryItemTransitionServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class, () -> real.recordRestored(item, CHALLENGE, ItemStatus.CONSUMED));

            assertEquals(1, captured.messages().size());
            assertTrue(captured.messages().get(0).startsWith("CRITICAL:"));
            assertTrue(captured.messages().get(0).contains(item.getId().toString()));
        }
    }

    @Test
    void aRestoredChargeOfAnotherAttemptIsAnotherRow() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(2);
        item.resolve(CHALLENGE, true, Instant.now());
        item.restoreCharge();

        real.recordRestored(item, CHALLENGE, ItemStatus.AVAILABLE);
        real.recordRestored(item, "chl-2", ItemStatus.AVAILABLE);
    }

    @Test
    void aRectificationCanSpendAndGiveBackTheSameItemInTheSameAttemptOnceMoreThanOnce() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, false, Instant.now());

        // Approved, disapproved, approved, disapproved: the shield is spent, comes back, is spent again.
        item.spendChargeForRectification(CHALLENGE);
        real.recordRectificationSpent(item, CHALLENGE, ItemStatus.AVAILABLE, 2);
        item.restoreCharge();
        real.recordRectificationRestored(item, CHALLENGE, ItemStatus.AVAILABLE, 3);
        item.spendChargeForRectification(CHALLENGE);
        real.recordRectificationSpent(item, CHALLENGE, ItemStatus.AVAILABLE, 4);
    }

    @Test
    void theSameRevisionTwiceIsABrokenRegistryAndRollsEverythingBack() {
        InventoryItemTransitionServiceImpl real = new InventoryItemTransitionServiceImpl(new InMemoryItemTransitions());
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, false, Instant.now());
        item.spendChargeForRectification(CHALLENGE);
        real.recordRectificationSpent(item, CHALLENGE, ItemStatus.AVAILABLE, 2);

        try (LogCapture captured = LogCapture.start(InventoryItemTransitionServiceImpl.class, Level.ERROR)) {
            assertThrows(IllegalStateException.class,
                    () -> real.recordRectificationSpent(item, CHALLENGE, ItemStatus.AVAILABLE, 2));

            assertEquals(1, captured.messages().size());
            assertTrue(captured.messages().get(0).startsWith("CRITICAL:"));
        }
    }

    @Test
    void theRectificationRowsHandedToTheRepositoryAreOfTheirOwnKind() {
        InventoryItemEntity item = reserved(3);
        item.resolve(CHALLENGE, false, Instant.now());
        item.spendChargeForRectification(CHALLENGE);
        when(repository.registerIfAbsent(any())).thenReturn(1);

        service.recordRectificationSpent(item, CHALLENGE, ItemStatus.AVAILABLE, 2);
        item.restoreCharge();
        service.recordRectificationRestored(item, CHALLENGE, ItemStatus.AVAILABLE, 3);

        ArgumentCaptor<InventoryItemTransitionEntity> rows = ArgumentCaptor.forClass(InventoryItemTransitionEntity.class);
        verify(repository, times(2)).registerIfAbsent(rows.capture());
        assertEquals(ItemTransitionType.RECTIFICATION_SPENT, rows.getAllValues().get(0).getTransitionType());
        assertEquals(ItemTransitionType.RECTIFICATION_RESTORED, rows.getAllValues().get(1).getTransitionType());
    }
}
