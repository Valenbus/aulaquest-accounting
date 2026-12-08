package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.inventory.RejectedItem;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort.PurchaseStatus;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

/** Equip/unequip transaction service: partial transitions and rejection reasons. */
@ExtendWith(MockitoExtension.class)
class InventoryItemTransactionServiceImplTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC);

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);

    private PurchaseStatus purchase = PurchaseStatus.CONFIRMED;
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final InventoryItemTransactionServiceImpl service = new InventoryItemTransactionServiceImpl(repository,
            accountPort, new MappersConfig().objectMapper(), new InventoryMetrics(meters),
            (accountId, orderId) -> purchase, CLOCK);

    @Test
    void equipTransitionsOwnedAvailableItem() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.PRACTICAL));

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(List.of(item.getId()), result.equipped());
        assertTrue(result.rejected().isEmpty());
        assertResultEvent(result, "ITEM_EQUIP_RESULT");
    }

    @Test
    void equipRejectsItemOwnedByAnotherStudent() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(OTHER, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.PRACTICAL));

        assertTrue(result.equipped().isEmpty());
        assertEquals(1, result.rejected().size());
        assertEquals(ItemRejectionReason.ITEM_NOT_OWNED_BY_STUDENT, result.rejected().get(0).reason());
    }

    @Test
    void equipRejectsItemNotInAvailableState() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(ACCOUNT, 2);
        item.equip(EquipmentRow.PRACTICAL);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.PRACTICAL));

        assertTrue(result.equipped().isEmpty());
        assertEquals(ItemRejectionReason.ITEM_NOT_AVAILABLE, result.rejected().get(0).reason());
    }

    @Test
    void aMixedRequestEquipsTheAvailableItemAndRejectsTheConsumedOneInTheSameCall() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity shield = available(ACCOUNT, 1);
        InventoryItemEntity consumedItem = available(ACCOUNT, 1);
        consumedItem.equip(EquipmentRow.PRACTICAL);
        consumedItem.reserve("chl-1");
        consumedItem.resolve("chl-1", true, Instant.now());
        when(repository.lockById(shield.getId())).thenReturn(Optional.of(shield));
        when(repository.lockById(consumedItem.getId())).thenReturn(Optional.of(consumedItem));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(shield.getId(), consumedItem.getId()), EquipmentRow.PRACTICAL));

        assertEquals(ItemStatus.EQUIPPED, shield.getStatus());
        assertEquals(List.of(shield.getId()), result.equipped());
        assertEquals(1, result.rejected().size());
        assertEquals(consumedItem.getId(), result.rejected().get(0).itemInstanceId());
        assertEquals(ItemRejectionReason.ITEM_NOT_AVAILABLE, result.rejected().get(0).reason());
        assertEquals(ItemStatus.CONSUMED, consumedItem.getStatus());
    }

    @Test
    void aMixedEquipRequestCountsTheItemThatChangedAndTheOneRejected() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity shield = available(ACCOUNT, 1);
        InventoryItemEntity foreign = available(OTHER, 1);
        when(repository.lockById(shield.getId())).thenReturn(Optional.of(shield));
        when(repository.lockById(foreign.getId())).thenReturn(Optional.of(foreign));

        service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(shield.getId(), foreign.getId()), EquipmentRow.PRACTICAL));

        assertEquals(1, equipment("equip", "changed"));
        assertEquals(1, equipment("equip", "rejected"));
        assertEquals(0, equipment("unequip", "changed"));
    }

    @Test
    void anUnequipRequestCountsUnderTheUnequipAction() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(ACCOUNT, 2);
        item.equip(EquipmentRow.PRACTICAL);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        service.unequipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT, List.of(item.getId())));

        assertEquals(1, equipment("unequip", "changed"));
        assertEquals(0, equipment("equip", "changed"));
    }

    private double equipment(String action, String result) {
        return meters.get(InventoryMetrics.EQUIPMENT).tag("action", action).tag("result", result).counter()
                .count();
    }

    @Test
    void unequipTransitionsOwnedEquippedItem() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(ACCOUNT, 2);
        item.equip(EquipmentRow.PRACTICAL);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.unequipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId())));

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(List.of(item.getId()), result.equipped());
        assertResultEvent(result, "ITEM_UNEQUIP_RESULT");
    }

    @Test
    void repeatedInstanceIdsAreProcessedOnce() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId(), item.getId()), EquipmentRow.PRACTICAL));

        assertEquals(1, result.equipped().size());
        verify(repository).lockById(item.getId());
    }

    @Test
    void resultEventIdIsDerivedFromTheCommandSoARetryKeepsIt() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        ItemEquipRequested request = new ItemEquipRequested(STUDENT, COHORT, List.of());

        EquipResult first = service.equipItems("evt-1", request);
        EquipResult second = service.equipItems("evt-1", request);

        String expected = InventoryEventIds.of("ITEM_EQUIP_RESULT", "evt-1");
        assertEquals(expected, first.reply().getEventId());
        assertEquals(expected, second.reply().getEventId());
    }

    @Test
    void theSelectionEquipsWhatIsMissingAndUnequipsWhatIsNotListed() {
        lockAccount(true);
        InventoryItemEntity toEquip = availableWithEffect("catalog-coins", "BOOST_COINS");
        InventoryItemEntity staysEquipped = equipped(ACCOUNT);
        InventoryItemEntity leftOut = equipped(ACCOUNT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(toEquip, staysEquipped, leftOut));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(toEquip.getId(), staysEquipped.getId()));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, toEquip.getStatus()),
                () -> assertEquals(ItemStatus.EQUIPPED, staysEquipped.getStatus()),
                () -> assertEquals(ItemStatus.AVAILABLE, leftOut.getStatus()),
                // equipped es el estado en que quedo la cuenta, no solo lo que se prendio.
                () -> assertEquals(List.of(toEquip.getId(), staysEquipped.getId()), ids(result.equipped())),
                () -> assertEquals(List.of(leftOut.getId()), result.unequipped()),
                () -> assertTrue(result.rejected().isEmpty()),
                () -> assertEquals(ACCOUNT, result.accountId()));
    }

    @Test
    void anEmptySelectionUnequipsEverything() {
        lockAccount(true);
        InventoryItemEntity one = equipped(ACCOUNT);
        InventoryItemEntity two = equipped(ACCOUNT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(one, two));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, practical());

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, one.getStatus()),
                () -> assertEquals(ItemStatus.AVAILABLE, two.getStatus()),
                () -> assertTrue(result.equipped().isEmpty()),
                () -> assertEquals(List.of(one.getId(), two.getId()), result.unequipped()));
    }

    @Test
    void repeatingTheSameSelectionChangesNothing() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        EquipSelectionResult first = service.replaceEquippedSelection(STUDENT, COHORT, practical(item.getId()));
        EquipSelectionResult second = service.replaceEquippedSelection(STUDENT, COHORT, practical(item.getId()));

        assertAll(
                () -> assertEquals(List.of(item.getId()), ids(first.equipped())),
                () -> assertEquals(List.of(item.getId()), ids(second.equipped())),
                () -> assertTrue(first.unequipped().isEmpty()),
                () -> assertTrue(second.unequipped().isEmpty()),
                () -> assertEquals(ItemStatus.EQUIPPED, item.getStatus()));
    }

    @Test
    void aReservedItemListedInItsRowStaysAsItIsAndIsNotRejected() {
        lockAccount(true);
        InventoryItemEntity reservedItem = equipped(ACCOUNT);
        reservedItem.reserve("chl-1");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(reservedItem));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(reservedItem.getId()));

        assertAll(
                () -> assertEquals(ItemStatus.RESERVED, reservedItem.getStatus()),
                () -> assertEquals(EquipmentRow.PRACTICAL, reservedItem.getEquippedRow()),
                () -> assertTrue(result.equipped().isEmpty()),
                () -> assertTrue(result.unequipped().isEmpty()),
                () -> assertTrue(result.rejected().isEmpty()));
    }

    @Test
    void aReservedItemListedInAnotherRowIsRejectedAndKeepsItsRow() {
        lockAccount(true);
        InventoryItemEntity reservedItem = equipped(ACCOUNT);
        reservedItem.reserve("chl-1");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(reservedItem));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                List.of(new EquipSelectionItem(reservedItem.getId(), EquipmentRow.THEORETICAL)));

        assertAll(
                () -> assertEquals(ItemStatus.RESERVED, reservedItem.getStatus()),
                () -> assertEquals(EquipmentRow.PRACTICAL, reservedItem.getEquippedRow()),
                () -> assertEquals(1, result.rejected().size()),
                () -> assertEquals(ItemRejectionReason.ITEM_NOT_AVAILABLE, result.rejected().get(0).reason()));
    }

    @Test
    void anIdThatIsNotTheirsIsRejectedWithoutLookingItUp() {
        lockAccount(true);
        UUID foreign = UUID.randomUUID();
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of());

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, practical(foreign));

        assertAll(
                () -> assertEquals(1, result.rejected().size()),
                () -> assertEquals(foreign, result.rejected().get(0).itemInstanceId()),
                // Un id ajeno no se busca: la respuesta no dice si existe en otra cuenta.
                () -> assertEquals(ItemRejectionReason.ITEM_NOT_OWNED_BY_STUDENT,
                        result.rejected().get(0).reason()));
        verify(repository).lockByAccountId(ACCOUNT);
        verifyNoMoreInteractions(repository);
    }

    @Test
    void anInactiveAccountEquipsNothing() {
        lockAccount(false);

        assertThrows(AccountInactiveException.class,
                () -> service.replaceEquippedSelection(STUDENT, COHORT, practical(UUID.randomUUID())));

        // La cuenta se bloquea y se corta ahi: ni se piden los items de la cuenta.
        verify(accountPort).lockByKey(STUDENT, COHORT);
        verifyNoInteractions(repository);
    }

    @Test
    void anOmittedLegacyReservationKeepsItsEquipmentSelection() {
        lockAccount(true);
        InventoryItemEntity reservedItem = equipped(ACCOUNT);
        reservedItem.reserve("chl-1");
        InventoryItemEntity other = availableWithEffect("catalog-coins", "BOOST_COINS");
        other.equip(EquipmentRow.PRACTICAL);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(reservedItem, other));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, practical(other.getId()));

        assertAll(
                // The legacy reservation and its original row remain intact.
                () -> assertEquals(ItemStatus.RESERVED, reservedItem.getStatus()),
                () -> assertEquals("chl-1", reservedItem.getReservedChallengeId()),
                () -> assertEquals(EquipmentRow.PRACTICAL, reservedItem.getEquippedRow()),
                () -> assertEquals(List.of(other.getId()), ids(result.equipped())),
                () -> assertTrue(result.unequipped().isEmpty()),
                () -> assertTrue(result.rejected().isEmpty()));
    }

    @Test
    void aSelectionThatOmitsAReservedItemDoesNotTouchItsRow() {
        lockAccount(true);
        InventoryItemEntity reservedItem = equipped(ACCOUNT);
        reservedItem.reserve("chl-1");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(reservedItem));

        service.replaceEquippedSelection(STUDENT, COHORT, List.of());

        assertEquals(EquipmentRow.PRACTICAL, reservedItem.getEquippedRow());
    }

    @Test
    void aSelectedConsumedItemIsRejectedAndStaysConsumed() {
        lockAccount(true);
        InventoryItemEntity consumed = available(ACCOUNT, 1);
        consumed.equip(EquipmentRow.PRACTICAL);
        consumed.reserve("chl-1");
        assertTrue(consumed.resolve("chl-1", true, Instant.now()), "the fixture item must reach CONSUMED");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(consumed));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, practical(consumed.getId()));

        assertAll(
                () -> assertEquals(ItemStatus.CONSUMED, consumed.getStatus()),
                () -> assertTrue(result.equipped().isEmpty()),
                () -> assertEquals(1, result.rejected().size()),
                () -> assertEquals(ItemRejectionReason.ITEM_NOT_AVAILABLE, result.rejected().get(0).reason()));
    }

    @Test
    void aRepeatedIdInTheSelectionIsAppliedAndAnsweredOnce() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, 2);
        UUID foreign = UUID.randomUUID();
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(item.getId(), item.getId(), foreign, foreign));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, item.getStatus()),
                () -> assertEquals(List.of(item.getId()), ids(result.equipped())),
                () -> assertEquals(1, result.rejected().size()),
                () -> assertEquals(foreign, result.rejected().get(0).itemInstanceId()));
    }

    @Test
    void theSelectionCountsWhatChangedUnderBothActions() {
        lockAccount(true);
        InventoryItemEntity toEquip = availableWithEffect("catalog-coins", "BOOST_COINS");
        InventoryItemEntity staysEquipped = equipped(ACCOUNT);
        InventoryItemEntity leftOut = equipped(ACCOUNT);
        InventoryItemEntity reservedItem = availableWithEffect("catalog-xp", "BOOST_XP");
        reservedItem.equip(EquipmentRow.PRACTICAL);
        reservedItem.reserve("chl-1");
        when(repository.lockByAccountId(ACCOUNT))
                .thenReturn(List.of(toEquip, staysEquipped, leftOut, reservedItem));

        service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(toEquip.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(staysEquipped.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(reservedItem.getId(), EquipmentRow.THEORETICAL)));

        assertAll(
                // staysEquipped ya estaba equipado: esta en la respuesta, no es un cambio.
                () -> assertEquals(1, equipment("equip", "changed")),
                () -> assertEquals(1, equipment("equip", "rejected")),
                () -> assertEquals(1, equipment("unequip", "changed")),
                () -> assertEquals(0, equipment("unequip", "rejected")));
    }

    @Test
    void aSelectionThatChangesNothingCountsNothing() {
        lockAccount(true);
        InventoryItemEntity item = equipped(ACCOUNT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        service.replaceEquippedSelection(STUDENT, COHORT, practical(item.getId()));

        assertAll(
                () -> assertEquals(0, equipment("equip", "changed")),
                () -> assertEquals(0, equipment("equip", "rejected")),
                () -> assertEquals(0, equipment("unequip", "changed")));
    }

    @Test
    void theSelectionLocksTheAccountBeforeItsItems() {
        lockAccount(true);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of());

        service.replaceEquippedSelection(STUDENT, COHORT, practical());

        // La cuenta primero y los items despues, el mismo orden que la reserva y la baja.
        InOrder order = inOrder(accountPort, repository);
        order.verify(accountPort).lockByKey(STUDENT, COHORT);
        order.verify(repository).lockByAccountId(ACCOUNT);
    }

    @Test
    void anItemWhosePurchaseIsNotConfirmedIsNotEquippedByTheCommand() {
        lockAccount(true);
        purchase = PurchaseStatus.NOT_CONFIRMED;
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.PRACTICAL));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, item.getStatus()),
                () -> assertTrue(result.equipped().isEmpty()),
                () -> assertEquals(List.of(new RejectedItem(item.getId(), ItemRejectionReason.PURCHASE_NOT_CONFIRMED)),
                        result.rejected()));
    }

    @Test
    void anItemWithoutAHoldIsNotEquippedByTheCommand() {
        lockAccount(true);
        purchase = PurchaseStatus.UNKNOWN;
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.PRACTICAL));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, item.getStatus()),
                () -> assertEquals(List.of(new RejectedItem(item.getId(), ItemRejectionReason.PURCHASE_NOT_CONFIRMED)),
                        result.rejected()));
    }

    @Test
    void anUnpaidItemCanStillBeUnequippedByTheCommand() {
        lockAccount(true);
        purchase = PurchaseStatus.NOT_CONFIRMED;
        InventoryItemEntity item = equipped(ACCOUNT);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.unequipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId())));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, item.getStatus()),
                () -> assertEquals(List.of(item.getId()), result.equipped()),
                () -> assertTrue(result.rejected().isEmpty()));
    }

    @Test
    void theSelectionDoesNotEquipAnItemWhosePurchaseIsNotConfirmed() {
        lockAccount(true);
        purchase = PurchaseStatus.NOT_CONFIRMED;
        InventoryItemEntity unpaid = available(ACCOUNT, 2);
        InventoryItemEntity alreadyEquipped = equipped(ACCOUNT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(unpaid, alreadyEquipped));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(unpaid.getId(), alreadyEquipped.getId()));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, unpaid.getStatus()),
                () -> assertEquals(ItemStatus.EQUIPPED, alreadyEquipped.getStatus()),
                () -> assertEquals(List.of(alreadyEquipped.getId()), ids(result.equipped())),
                () -> assertEquals(List.of(new RejectedItem(unpaid.getId(),
                        ItemRejectionReason.PURCHASE_NOT_CONFIRMED)), result.rejected()));
    }

    @Test
    void theSelectionKeepsTheRowOfEachItem() {
        lockAccount(true);
        InventoryItemEntity theoretical = available(ACCOUNT, 2);
        InventoryItemEntity practical = available(ACCOUNT, 2);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(theoretical, practical));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(theoretical.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(practical.getId(), EquipmentRow.PRACTICAL)));

        assertAll(
                () -> assertEquals(EquipmentRow.THEORETICAL, theoretical.getEquippedRow()),
                () -> assertEquals(EquipmentRow.PRACTICAL, practical.getEquippedRow()),
                () -> assertEquals(List.of(new EquipSelectionItem(theoretical.getId(), EquipmentRow.THEORETICAL),
                        new EquipSelectionItem(practical.getId(), EquipmentRow.PRACTICAL)), result.equipped()));
    }

    @Test
    void anEquippedItemListedInAnotherRowMovesWithoutBeingUnequipped() {
        lockAccount(true);
        InventoryItemEntity item = equipped(ACCOUNT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                List.of(new EquipSelectionItem(item.getId(), EquipmentRow.THEORETICAL)));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, item.getStatus()),
                () -> assertEquals(EquipmentRow.THEORETICAL, item.getEquippedRow()),
                () -> assertTrue(result.unequipped().isEmpty()),
                // Cambiar de fila no es equipar algo nuevo.
                () -> assertEquals(0, equipment("equip", "changed")));
    }

    @Test
    void aRowThatDoesNotAdmitTheScopeIsRejected() {
        lockAccount(true);
        InventoryItemEntity practicalOnly = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        InventoryItemEntity theoreticalOnly = available(ACCOUNT, ApplicableChallengeScope.THEORETICAL_ONLY);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(practicalOnly, theoreticalOnly));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(practicalOnly.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(theoreticalOnly.getId(), EquipmentRow.PRACTICAL)));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, practicalOnly.getStatus()),
                () -> assertEquals(ItemStatus.AVAILABLE, theoreticalOnly.getStatus()),
                () -> assertTrue(result.equipped().isEmpty()),
                () -> assertEquals(List.of(
                        new RejectedItem(practicalOnly.getId(), ItemRejectionReason.ROW_NOT_ALLOWED),
                        new RejectedItem(theoreticalOnly.getId(), ItemRejectionReason.ROW_NOT_ALLOWED)),
                        result.rejected()));
    }

    @Test
    void eachScopeIsEquippedInTheRowsItAdmits() {
        lockAccount(true);
        InventoryItemEntity practicalOnly = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        InventoryItemEntity theoreticalOnly = available(ACCOUNT, ApplicableChallengeScope.THEORETICAL_ONLY);
        InventoryItemEntity all = availableWithEffect("catalog-all", "BOOST_XP", ApplicableChallengeScope.ALL);
        InventoryItemEntity allPractical = availableWithEffect("catalog-all-2", "EXTRA_LIFE",
                ApplicableChallengeScope.ALL);
        when(repository.lockByAccountId(ACCOUNT))
                .thenReturn(List.of(practicalOnly, theoreticalOnly, all, allPractical));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(practicalOnly.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(theoreticalOnly.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(all.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(allPractical.getId(), EquipmentRow.PRACTICAL)));

        assertAll(
                () -> assertEquals(4, result.equipped().size()),
                () -> assertTrue(result.rejected().isEmpty()));
    }

    @Test
    void anEquippedItemListedInARowItDoesNotAdmitStaysWhereItWas() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        item.equip(EquipmentRow.PRACTICAL);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                List.of(new EquipSelectionItem(item.getId(), EquipmentRow.THEORETICAL)));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, item.getStatus()),
                () -> assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow()),
                () -> assertEquals(List.of(new EquipSelectionItem(item.getId(), EquipmentRow.PRACTICAL)),
                        result.equipped()),
                () -> assertEquals(List.of(new RejectedItem(item.getId(), ItemRejectionReason.ROW_NOT_ALLOWED)),
                        result.rejected()));
    }

    @Test
    void aRepeatedIdKeepsTheRowOfItsFirstOccurrence() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, 2);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(item));

        service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(item.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(item.getId(), EquipmentRow.PRACTICAL)));

        assertEquals(EquipmentRow.THEORETICAL, item.getEquippedRow());
    }

    @ParameterizedTest
    @ValueSource(strings = {"BOOST_COINS", "ABSORB_FAILURE", "BOOST_XP"})
    void theSelectionRejectsAnotherInstanceOfTheSameEffectInOneRow(String effect) {
        lockAccount(true);
        InventoryItemEntity first = availableWithEffect("catalog-a", effect);
        InventoryItemEntity second = availableWithEffect("catalog-b", effect);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(first, second));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(first.getId(), second.getId()));

        assertEquals(1, result.equipped().size());
        assertEquals(1, result.rejected().size());
        assertEquals(ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW, result.rejected().get(0).reason());
        assertEquals(1, List.of(first, second).stream()
                .filter(item -> item.getStatus() == ItemStatus.EQUIPPED).count());
        assertEquals(1, List.of(first, second).stream()
                .filter(item -> item.getStatus() == ItemStatus.AVAILABLE).count());
    }

    @Test
    void theSelectionAllowsTheSameEffectInDifferentRows() {
        lockAccount(true);
        InventoryItemEntity practical = availableWithEffect("catalog-a", "BOOST_COINS");
        InventoryItemEntity theoretical = availableWithEffect("catalog-b", "BOOST_COINS");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(practical, theoretical));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(practical.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(theoretical.getId(), EquipmentRow.THEORETICAL)));

        assertEquals(2, result.equipped().size());
        assertTrue(result.rejected().isEmpty());
    }

    @Test
    void theSelectionAlsoRejectsTwoInstancesOfTheSameCatalogItem() {
        lockAccount(true);
        InventoryItemEntity first = availableWithEffect("catalog-a", "BOOST_COINS");
        InventoryItemEntity second = availableWithEffect("catalog-a", "BOOST_COINS");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(first, second));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(first.getId(), second.getId()));

        assertEquals(1, result.equipped().size());
        assertEquals(ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW, result.rejected().get(0).reason());
    }

    @Test
    void anAlreadyEquippedInstanceKeepsItsPlaceEvenWhenTheAvailableOneIsReadFirst() {
        lockAccount(true);
        InventoryItemEntity incumbent = availableWithEffect("catalog-a", "BOOST_COINS");
        incumbent.equip(EquipmentRow.PRACTICAL);
        InventoryItemEntity newcomer = availableWithEffect("catalog-b", "BOOST_COINS");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(newcomer, incumbent));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(incumbent.getId(), newcomer.getId()));

        assertEquals(ItemStatus.EQUIPPED, incumbent.getStatus());
        assertEquals(ItemStatus.AVAILABLE, newcomer.getStatus());
        assertEquals(List.of(incumbent.getId()), ids(result.equipped()));
        assertTrue(result.unequipped().isEmpty());
        assertEquals(List.of(new RejectedItem(newcomer.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW)),
                result.rejected());
    }

    @Test
    void anOccupiedDestinationKeepsTheMoverInItsOriginalRow() {
        lockAccount(true);
        InventoryItemEntity incumbent = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        incumbent.equip(EquipmentRow.PRACTICAL);
        InventoryItemEntity mover = availableWithEffect("catalog-b", "BOOST_COINS");
        mover.equip(EquipmentRow.THEORETICAL);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(mover, incumbent));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(mover.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(incumbent.getId(), EquipmentRow.THEORETICAL)));

        assertEquals(ItemStatus.EQUIPPED, incumbent.getStatus());
        assertEquals(EquipmentRow.PRACTICAL, incumbent.getEquippedRow());
        assertEquals(ItemStatus.EQUIPPED, mover.getStatus());
        assertEquals(EquipmentRow.THEORETICAL, mover.getEquippedRow());
        assertEquals(List.of(new EquipSelectionItem(mover.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(incumbent.getId(), EquipmentRow.PRACTICAL)), result.equipped());
        assertTrue(result.unequipped().isEmpty());
        assertEquals(List.of(new RejectedItem(mover.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW),
                new RejectedItem(incumbent.getId(), ItemRejectionReason.ROW_NOT_ALLOWED)), result.rejected());
    }

    @Test
    void aRejectedMoveKeepsItsSourceAheadOfAnAvailableInstance() {
        lockAccount(true);
        InventoryItemEntity incumbent = availableWithEffect("catalog-a", "BOOST_COINS");
        incumbent.equip(EquipmentRow.PRACTICAL);
        InventoryItemEntity mover = availableWithEffect("catalog-b", "BOOST_COINS");
        mover.equip(EquipmentRow.THEORETICAL);
        InventoryItemEntity newcomer = availableWithEffect("catalog-c", "BOOST_COINS");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(newcomer, mover, incumbent));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(newcomer.getId(), EquipmentRow.THEORETICAL),
                new EquipSelectionItem(mover.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(incumbent.getId(), EquipmentRow.PRACTICAL)));

        assertEquals(ItemStatus.AVAILABLE, newcomer.getStatus());
        assertEquals(ItemStatus.EQUIPPED, mover.getStatus());
        assertEquals(EquipmentRow.THEORETICAL, mover.getEquippedRow());
        assertEquals(List.of(mover.getId(), incumbent.getId()), ids(result.equipped()));
        assertTrue(result.unequipped().isEmpty());
        assertEquals(List.of(new RejectedItem(newcomer.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW),
                new RejectedItem(mover.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW)), result.rejected());
    }

    @Test
    void aLegacySelectionWithTwoEquippedInstancesKeepsOne() {
        lockAccount(true);
        InventoryItemEntity first = availableWithEffect("catalog-a", "BOOST_COINS");
        InventoryItemEntity second = availableWithEffect("catalog-b", "BOOST_COINS");
        first.equip(EquipmentRow.PRACTICAL);
        second.equip(EquipmentRow.PRACTICAL);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(first, second));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(first.getId(), second.getId()));

        assertEquals(ItemStatus.EQUIPPED, first.getStatus());
        assertEquals(ItemStatus.AVAILABLE, second.getStatus());
        assertEquals(List.of(second.getId()), result.unequipped());
        assertEquals(List.of(new RejectedItem(second.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW)),
                result.rejected());
    }

    @Test
    void theCommandRejectsAnEffectAlreadyEquippedInTheRow() {
        lockAccount(true);
        InventoryItemEntity existing = availableWithEffect("catalog-a", "BOOST_XP");
        existing.equip(EquipmentRow.PRACTICAL);
        InventoryItemEntity incoming = availableWithEffect("catalog-b", "BOOST_XP");
        when(repository.findByAccountIdAndStatusIn(ACCOUNT,
                java.util.Set.of(ItemStatus.EQUIPPED, ItemStatus.RESERVED)))
                .thenReturn(List.of(existing));
        when(repository.lockById(incoming.getId())).thenReturn(Optional.of(incoming));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(incoming.getId()), EquipmentRow.PRACTICAL));

        assertEquals(ItemStatus.AVAILABLE, incoming.getStatus());
        assertEquals(List.of(new RejectedItem(incoming.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW)),
                result.rejected());
    }

    @Test
    void theCommandRejectsAnEffectInUseInTheRow() {
        lockAccount(true);
        InventoryItemEntity inUse = availableWithEffect("catalog-a", "BOOST_XP");
        inUse.equip(EquipmentRow.PRACTICAL);
        inUse.reserve("chl-1");
        InventoryItemEntity incoming = availableWithEffect("catalog-b", "BOOST_XP");
        when(repository.findByAccountIdAndStatusIn(ACCOUNT,
                java.util.Set.of(ItemStatus.EQUIPPED, ItemStatus.RESERVED))).thenReturn(List.of(inUse));
        when(repository.lockById(incoming.getId())).thenReturn(Optional.of(incoming));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(incoming.getId()), EquipmentRow.PRACTICAL));

        assertEquals(ItemStatus.AVAILABLE, incoming.getStatus());
        assertEquals(List.of(new RejectedItem(incoming.getId(), ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW)),
                result.rejected());
    }

    @Test
    void aReservedItemHoldsItsEffectInItsRowListedOrNot() {
        lockAccount(true);
        InventoryItemEntity inUse = availableWithEffect("catalog-a", "BOOST_XP");
        inUse.equip(EquipmentRow.PRACTICAL);
        inUse.reserve("chl-1");
        InventoryItemEntity incoming = availableWithEffect("catalog-b", "BOOST_XP");
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(incoming, inUse));

        EquipSelectionResult listed = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(inUse.getId(), incoming.getId()));
        EquipSelectionResult omitted = service.replaceEquippedSelection(STUDENT, COHORT,
                practical(incoming.getId()));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, incoming.getStatus()),
                () -> assertEquals(ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW, listed.rejected().get(0).reason()),
                () -> assertEquals(ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW, omitted.rejected().get(0).reason()));
    }

    @Test
    void theCommandWithoutRowEquipsAnItemWhoseScopeAdmitsOnlyOne() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, ApplicableChallengeScope.THEORETICAL_ONLY);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId())));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, item.getStatus()),
                () -> assertEquals(EquipmentRow.THEORETICAL, item.getEquippedRow()),
                () -> assertEquals(List.of(item.getId()), result.equipped()));
    }

    @Test
    void theCommandWithoutRowEquipsAnAllItemInAllChallenges() {
        lockAccount(true);
        InventoryItemEntity all = available(ACCOUNT, ApplicableChallengeScope.ALL);
        InventoryItemEntity withoutScope = available(ACCOUNT, 2);
        when(repository.lockById(all.getId())).thenReturn(Optional.of(all));
        when(repository.lockById(withoutScope.getId())).thenReturn(Optional.of(withoutScope));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(all.getId(), withoutScope.getId())));

        assertAll(
                () -> assertEquals(ItemStatus.EQUIPPED, all.getStatus()),
                () -> assertEquals(EquipmentRow.ALL_CHALLENGES, all.getEquippedRow()),
                () -> assertEquals(EquipmentRow.ALL_CHALLENGES, withoutScope.getEquippedRow()),
                () -> assertEquals(List.of(all.getId(), withoutScope.getId()), result.equipped()),
                () -> assertTrue(result.rejected().isEmpty()));
    }

    @Test
    void allChallengesOnlyAdmitsAnItemOfScopeAll() {
        lockAccount(true);
        InventoryItemEntity practicalOnly = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        InventoryItemEntity theoreticalOnly = availableWithEffect("catalog-th", "BOOST_XP",
                ApplicableChallengeScope.THEORETICAL_ONLY);
        InventoryItemEntity all = availableWithEffect("catalog-all", "EXTRA_LIFE", ApplicableChallengeScope.ALL);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(practicalOnly, theoreticalOnly, all));

        EquipSelectionResult result = service.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(practicalOnly.getId(), EquipmentRow.ALL_CHALLENGES),
                new EquipSelectionItem(theoreticalOnly.getId(), EquipmentRow.ALL_CHALLENGES),
                new EquipSelectionItem(all.getId(), EquipmentRow.ALL_CHALLENGES)));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, practicalOnly.getStatus()),
                () -> assertEquals(ItemStatus.AVAILABLE, theoreticalOnly.getStatus()),
                () -> assertEquals(EquipmentRow.ALL_CHALLENGES, all.getEquippedRow()),
                () -> assertEquals(List.of(
                        new RejectedItem(practicalOnly.getId(), ItemRejectionReason.ROW_NOT_ALLOWED),
                        new RejectedItem(theoreticalOnly.getId(), ItemRejectionReason.ROW_NOT_ALLOWED)),
                        result.rejected()));
    }

    @Test
    void theCommandRejectsARowThatDoesNotAdmitTheScope() {
        lockAccount(true);
        InventoryItemEntity item = available(ACCOUNT, ApplicableChallengeScope.PRACTICAL_ONLY);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        EquipResult result = service.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(item.getId()), EquipmentRow.THEORETICAL));

        assertAll(
                () -> assertEquals(ItemStatus.AVAILABLE, item.getStatus()),
                () -> assertEquals(List.of(new RejectedItem(item.getId(), ItemRejectionReason.ROW_NOT_ALLOWED)),
                        result.rejected()));
    }

    private static List<EquipSelectionItem> practical(UUID... ids) {
        return Arrays.stream(ids).map(id -> new EquipSelectionItem(id, EquipmentRow.PRACTICAL)).toList();
    }

    private static List<UUID> ids(List<EquipSelectionItem> items) {
        return items.stream().map(EquipSelectionItem::itemInstanceId).toList();
    }

    private static InventoryItemEntity available(UUID accountId, ApplicableChallengeScope scope) {
        return InventoryItemEntity.create(accountId, "system",
                new ItemSnapshot("cat-1", "Boost", "BOOST", "BOOST_COINS", scope, "ord-" + scope, 1, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
    }

    private void lockAccount(boolean active) {
        when(accountPort.lockByKey(STUDENT, COHORT))
                .thenReturn(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, active));
    }

    private static InventoryItemEntity equipped(UUID accountId) {
        InventoryItemEntity item = available(accountId, 2);
        item.equip(EquipmentRow.PRACTICAL);
        return item;
    }

    private static void assertResultEvent(EquipResult result, String eventType) {
        OutboxMessage reply = result.reply();
        assertEquals(eventType, reply.getEventType());
        assertEquals(InventoryEventIds.of(eventType, "evt-1"), reply.getEventId());
        assertEquals("INVENTORY_ITEM", reply.getAggregateType());
        assertEquals(ACCOUNT.toString(), reply.getAggregateId());
        assertEquals(STUDENT + ":" + COHORT, reply.getPartitionKey());
    }

    private static InventoryItemEntity available(UUID accountId, int maxCharges) {
        return InventoryItemEntity.create(accountId, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
    }

    private static InventoryItemEntity availableWithEffect(String catalogId, String effect) {
        return availableWithEffect(catalogId, effect, ApplicableChallengeScope.ALL);
    }

    private static InventoryItemEntity availableWithEffect(String catalogId, String effect,
            ApplicableChallengeScope scope) {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot(catalogId, "Item", catalogId, effect, scope, "order-" + catalogId,
                        1, null, null, null, InventoryItemFixtures.factorFor(effect), true));
    }
}
