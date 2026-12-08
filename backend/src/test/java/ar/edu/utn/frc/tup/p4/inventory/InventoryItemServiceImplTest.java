package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ConsumptionRule;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderItemMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderRevokedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditResult;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransitionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.node.BooleanNode;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.event.Level;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Item creation service: ceiling resolution, account checks and one credited event. */
@ExtendWith(MockitoExtension.class)
class InventoryItemServiceImplTest {
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-11-05T12:00:00Z"), ZoneOffset.UTC);

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final UUID OTHER = UUID.randomUUID();
    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";
    private static final String CHALLENGE = "chl-1";

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
    private final OutboxEventPort outboxPort = mock(OutboxEventPort.class);

    private final RevokedOrderRepository revokedOrders = mock(RevokedOrderRepository.class);
    private final InMemoryItemTransitions transitionRows = new InMemoryItemTransitions();

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final InventoryItemServiceImpl service = new InventoryItemServiceImpl(repository, accountPort,
            outboxPort, new MappersConfig().objectMapper(), new InventoryMetrics(meters), new AuditLogger(),
            revokedOrders, new InventoryItemTransitionServiceImpl(transitionRows), CLOCK);

    @Test
    void aSecondConfirmationOfARevokedItemIsNotAnsweredAsCredited() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity revoked = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-7", 2, null, null, null, null, true));
        revoked.revoke();
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-7")).thenReturn(Optional.of(revoked));

        assertThrows(OrderRevokedException.class, () -> service.creditItem("evt-2",
                new ItemConfirmed(STUDENT, COHORT, "ord-7", "cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", 2,
                        "ALL", null, null, null, null, null, BooleanNode.TRUE)));

        verifyNoInteractions(outboxPort);
    }

    @Test
    void anOrderThatWasRevokedIsNotCredited() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-7")).thenReturn(Optional.empty());
        when(revokedOrders.isRevoked(ACCOUNT, "ord-7")).thenReturn(true);

        assertThrows(OrderRevokedException.class, () -> service.creditItem("evt-1",
                new ItemConfirmed(STUDENT, COHORT, "ord-7", "cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", 2,
                        "ALL", null, null, null, null, null, BooleanNode.TRUE)));

        verify(repository, never()).insert(any());
        verifyNoInteractions(outboxPort);
    }

    @Test
    void createsAvailableInstanceWithResolvedChargesAndEmitsCredited() throws Exception {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        InventoryItemEntity item = createItemInstance(service, "evt-1", confirmed("ITEM-PLACEHOLDER-1"));

        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(1, item.getMaxCharges());
        assertEquals(1, item.getRemainingUses());
        assertEquals(ACCOUNT, item.getAccountId());
        assertEquals("Shield", item.getItemName());
        verify(repository).insert(item);
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals("ITEM_CREDITED", captured.getValue().getEventType());
        assertEquals(InventoryEventIds.of("ITEM_CREDITED", "evt-1"), captured.getValue().getEventId());
        ItemCreditedPayload payload = new MappersConfig().objectMapper().readValue(captured.getValue().getPayload(),
                ItemCreditedPayload.class);
        assertEquals("ord-1", payload.sourceReferenceId());
    }

    @Test
    void creditedEventIdIsDerivedFromTheConfirmationSoARetryKeepsIt() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        createItemInstance(service, "evt-1", confirmed("ITEM-PLACEHOLDER-1"));
        createItemInstance(service, "evt-1", confirmed("ITEM-PLACEHOLDER-1"));

        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort, times(2)).append(captured.capture());
        assertEquals(captured.getAllValues().get(0).getEventId(), captured.getAllValues().get(1).getEventId());
    }

    @Test
    void anyCatalogItemIsAcceptedAndTheChargesComeFromTheEvent() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        InventoryItemEntity item = createItemInstance(service, "evt-1", confirmed("42", 5, "ALL"));

        assertEquals("42", item.getCatalogItemId());
        assertEquals(5, item.getMaxCharges());
        assertEquals(5, item.getRemainingUses());
    }

    @Test
    void theScopeChosenByTheProfessorIsStored() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        InventoryItemEntity item = createItemInstance(service, "evt-1", confirmed("42", 2, "PRACTICAL_ONLY"));

        assertEquals(ApplicableChallengeScope.PRACTICAL_ONLY, item.getApplicableChallengeScope());
    }

    @Test
    void theScopeOfTheEventIsStored() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        InventoryItemEntity item = createItemInstance(service, "evt-1", confirmed("42", 2, "ALL"));

        assertEquals(ApplicableChallengeScope.ALL, item.getApplicableChallengeScope());
    }

    @Test
    void missingAccountPropagatesTheCanonicalException() {
        when(accountPort.lockByKey(STUDENT, COHORT)).thenThrow(new AccountNotFoundException(STUDENT, COHORT));
        assertThrows(AccountNotFoundException.class,
                () -> createItemInstance(service, "evt-1", confirmed("ITEM-PLACEHOLDER-1")));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void inactiveAccountIsRejectedWithoutAnyWrite() {
        InventoryAccountHandleStub inactive = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, false);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(inactive);
        assertThrows(AccountInactiveException.class,
                () -> createItemInstance(service, "evt-1", confirmed("ITEM-PLACEHOLDER-1")));
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void theOrderIsLookedUpOnTheLockedAccountBeforeAnythingIsInserted() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        service.creditItem("evt-1", confirmed("ITEM-PLACEHOLDER-1"));

        InOrder order = inOrder(accountPort, repository);
        order.verify(accountPort).lockByKey(STUDENT, COHORT);
        order.verify(repository).lockByAccountIdAndOrderId(ACCOUNT, "ord-1");
        order.verify(repository).insert(any());
    }

    @Test
    void aRepeatedOrderCreatesNothingAndAnswersWithTheCreditedOfTheSameInstance() throws Exception {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        InventoryItemEntity existing = existingItem("ITEM-PLACEHOLDER-1");
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-1")).thenReturn(Optional.of(existing));

        ItemCreditResult result = service.creditItem("evt-2", confirmed("ITEM-PLACEHOLDER-1"));

        assertEquals(ItemCreditResult.Outcome.DUPLICATE, result.outcome());
        assertEquals(existing, result.item());
        verify(repository, never()).insert(any());
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals("ITEM_CREDITED", captured.getValue().getEventType());
        assertEquals(InventoryEventIds.of("ITEM_CREDITED", "evt-2"), captured.getValue().getEventId());
        ItemCreditedPayload payload = new MappersConfig().objectMapper().readValue(captured.getValue().getPayload(),
                ItemCreditedPayload.class);
        assertEquals(existing.getId(), payload.itemInstanceId());
        assertEquals(0, count(InventoryMetrics.CREDIT, "credited"));
        assertEquals(1, count(InventoryMetrics.CREDIT, "duplicate"));
        assertEquals(0, count(InventoryMetrics.CREDIT, "rejected"));
    }

    @Test
    void anOrderThatArrivesForAnotherCatalogItemCreatesNothingAndLeavesACriticalLine() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-1"))
                .thenReturn(Optional.of(existingItem("cat-A")));

        try (LogCapture captured = LogCapture.start(InventoryItemServiceImpl.class, Level.ERROR)) {
            // Answered with ITEM_CREDIT_FAILED by the reporting handler, which counts it (#521, INV-02).
            assertThrows(OrderItemMismatchException.class,
                    () -> service.creditItem("evt-2", confirmed("cat-B")));

            assertEquals(1, captured.messages().size());
            assertTrue(captured.messages().get(0).startsWith("CRITICAL:"));
            assertTrue(captured.messages().get(0).contains("ord-1"));
        }
        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
        assertEquals(0, count(InventoryMetrics.CREDIT, "credited"));
        assertEquals(0, count(InventoryMetrics.CREDIT, "duplicate"));
        assertEquals(0, count(InventoryMetrics.CREDIT, "rejected"));
    }

    @Test
    void anInactiveAccountWithANewOrderIsRejectedWithoutAnyWrite() {
        InventoryAccountHandleStub inactive = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, false);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(inactive);
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-1")).thenReturn(Optional.empty());

        assertThrows(AccountInactiveException.class,
                () -> service.creditItem("evt-1", confirmed("ITEM-PLACEHOLDER-1")));

        verify(repository, never()).insert(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void anOrderAlreadyCreditedIsAnsweredWithItsItemEvenAfterTheUnenrollment() {
        // #521, INV-03: the order is looked up before the account state, like a life purchase.
        InventoryAccountHandleStub inactive = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, false);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(inactive);
        InventoryItemEntity existing = existingItem("cat-A");
        when(repository.lockByAccountIdAndOrderId(ACCOUNT, "ord-1")).thenReturn(Optional.of(existing));

        ItemCreditResult result = service.creditItem("evt-2", confirmed("cat-A"));

        assertEquals(ItemCreditResult.Outcome.DUPLICATE, result.outcome());
        verify(repository, never()).insert(any());
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals("ITEM_CREDITED", captured.getValue().getEventType());
    }

    private static InventoryItemEntity existingItem(String catalogItemId) {
        return InventoryItemEntity.create(ACCOUNT, "test", new ItemSnapshot(catalogItemId, "Shield", "SHIELD",
                "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", 1, null, null, null, null, true));
    }

    private static ItemConfirmed confirmed(String catalogItemId) {
        return confirmed(catalogItemId, 1, "ALL");
    }

    private static ItemConfirmed confirmed(String catalogItemId, Integer maxCharges, String scope) {
        return new ItemConfirmed(STUDENT, COHORT, "ord-1", catalogItemId, "Shield", "SHIELD", "ABSORB_FAILURE",
                maxCharges, scope, null, null, null, null, null, BooleanNode.TRUE);
    }

    @Test
    void reserveTransitionsEquippedItemsAndReturnsTheirEffect() {
        InventoryItemEntity item = equippedItem(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        List<ReservedItem> result = service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()));

        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals(CHALLENGE, item.getReservedChallengeId());
        assertEquals(List.of(new ReservedItem(item.getId(), item.getItemEffect(), null)), result);
    }

    @Test
    void reserveIsAllOrNothingWhenOneItemBelongsToAnotherAccount() {
        InventoryItemEntity own = equippedItem(ACCOUNT, 2);
        InventoryItemEntity other = equippedItem(OTHER, 2);
        when(repository.lockById(own.getId())).thenReturn(Optional.of(own));
        when(repository.lockById(other.getId())).thenReturn(Optional.of(other));

        ItemNotAvailableException exception = assertThrows(ItemNotAvailableException.class,
                () -> service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(own.getId(), other.getId())));

        assertEquals("Items not available to reserve: " + List.of(other.getId()), exception.getMessage());
        assertEquals(ItemStatus.EQUIPPED, own.getStatus());
    }

    @Test
    void reserveIsAllOrNothingWhenOneItemIsNotEquipped() {
        InventoryItemEntity equipped = equippedItem(ACCOUNT, 2);
        InventoryItemEntity available = available(ACCOUNT, 2);
        when(repository.lockById(equipped.getId())).thenReturn(Optional.of(equipped));
        when(repository.lockById(available.getId())).thenReturn(Optional.of(available));

        assertThrows(ItemNotAvailableException.class, () -> service.reserveItemsForChallenge(ACCOUNT, CHALLENGE,
                List.of(equipped.getId(), available.getId())));

        assertEquals(ItemStatus.EQUIPPED, equipped.getStatus());
        assertEquals(ItemStatus.AVAILABLE, available.getStatus());
    }

    @Test
    void reserveProcessesARepeatedInstanceIdOnce() {
        InventoryItemEntity item = equippedItem(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        List<ReservedItem> result = service.reserveItemsForChallenge(ACCOUNT, CHALLENGE,
                List.of(item.getId(), item.getId()));

        assertEquals(1, result.size());
        verify(repository).lockById(item.getId());
    }

    @Test
    void reserveRejectsANullAccountId() {
        assertThrows(IllegalArgumentException.class,
                () -> service.reserveItemsForChallenge(null, CHALLENGE, List.of(UUID.randomUUID())));
        verify(repository, never()).lockById(any());
    }

    @Test
    void aCreditedItemCountsOnceAsCredited() {
        InventoryAccountHandleStub account = new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true);
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(account);

        createItemInstance(service, "evt-1", confirmed("cat-1"));

        assertEquals(1, count(InventoryMetrics.CREDIT, "credited"));
    }

    @Test
    void aCreditThatFailsCountsNothing() {
        when(accountPort.lockByKey(STUDENT, COHORT)).thenThrow(new AccountNotFoundException(STUDENT, COHORT));

        assertThrows(AccountNotFoundException.class, () -> createItemInstance(service, "evt-1", confirmed("cat-1")));

        assertEquals(0, count(InventoryMetrics.CREDIT, "credited"));
    }

    @Test
    void reservingAnItemRecordsOneReservedRow() {
        InventoryItemEntity item = equippedItem(ACCOUNT, 3);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()));

        assertEquals(1, transitionRows.rows().size());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RESERVED, row.getTransitionType());
        assertEquals(ItemStatus.EQUIPPED, row.getFromStatus());
        assertEquals(ItemStatus.RESERVED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(3, row.getRemainingUsesAfter());
        assertEquals(item.getId(), row.getItemId());
        assertEquals(ACCOUNT, row.getAccountId());
        assertEquals(CHALLENGE, row.getChallengeId());
    }

    @Test
    void releasingAnItemRecordsOneReleasedRowWithoutSpendingACharge() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 3, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE);

        assertEquals(1, transitionRows.rows().size());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RELEASED, row.getTransitionType());
        assertEquals(ItemStatus.RESERVED, row.getFromStatus());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(3, row.getRemainingUsesAfter());
        assertEquals(CHALLENGE, row.getChallengeId());
    }

    @Test
    void resolvingWithoutSpendingARecordsAResolvedRowWithoutACharge() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 3, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(), "evt-1", "motor-test");

        assertEquals(1, transitionRows.rows().size());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RESOLVED, row.getTransitionType());
        assertEquals(ItemStatus.RESERVED, row.getFromStatus());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertEquals(3, row.getRemainingUsesAfter());
    }

    @Test
    void resolvingASpentChargeRecordsItAndTheChargesThatAreLeft() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 3, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-1", "motor-test");

        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RESOLVED, row.getTransitionType());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertTrue(row.isChargeSpent());
        assertEquals(2, row.getRemainingUsesAfter());
    }

    @Test
    void resolvingTheLastChargeRecordsConsumed() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 1, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-1", "motor-test");

        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemStatus.CONSUMED, row.getToStatus());
        assertTrue(row.isChargeSpent());
        assertEquals(0, row.getRemainingUsesAfter());
    }

    @Test
    void aRetriedReservationOfTheAttemptWritesNoNewRows() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.reserveApplicableItemsForChallenge(ACCOUNT, CHALLENGE, "PRACTICAL", ItemSelectionFilter.none(),
                false);

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void withoutRestrictionsTheEquippedItemsAreReserved() {
        InventoryItemEntity equipped = equippedItem(ACCOUNT, 2);
        when(repository.findByAccountIdAndStatusIn(ACCOUNT, java.util.Set.of(ItemStatus.EQUIPPED)))
                .thenReturn(List.of(equipped));
        when(repository.lockById(equipped.getId())).thenReturn(Optional.of(equipped));

        List<ReservedItem> reserved = service.reserveApplicableItemsForChallenge(ACCOUNT, CHALLENGE, "PRACTICAL",
                ItemSelectionFilter.none(), false);

        assertEquals(List.of(equipped.getId()), reserved.stream().map(ReservedItem::itemInstanceId).toList());
        assertEquals(ItemStatus.RESERVED, equipped.getStatus());
    }

    @Test
    void nothingIsReservedWhenTheChallengeDoesNotAllowItems() {
        assertNothingIsReserved(new ItemSelectionFilter(false, null, null));
    }

    @Test
    void nothingIsReservedWhenTheChallengeCapIsZero() {
        assertNothingIsReserved(new ItemSelectionFilter(null, null, 0));
    }

    private void assertNothingIsReserved(ItemSelectionFilter filter) {
        InventoryItemEntity equipped = equippedItem(ACCOUNT, 2);
        when(repository.findByAccountIdAndStatusIn(ACCOUNT, java.util.Set.of(ItemStatus.EQUIPPED)))
                .thenReturn(List.of(equipped));
        // The item can be locked, so a missing guard would really reserve it.
        when(repository.lockById(equipped.getId())).thenReturn(Optional.of(equipped));

        assertTrue(service.reserveApplicableItemsForChallenge(ACCOUNT, CHALLENGE, "PRACTICAL", filter, false)
                .isEmpty());
        assertEquals(ItemStatus.EQUIPPED, equipped.getStatus());
        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void reservingSeveralItemsRecordsOneRowForEachOfThem() {
        InventoryItemEntity first = equippedItem(ACCOUNT, 2);
        InventoryItemEntity second = equippedItem(ACCOUNT, 1);
        when(repository.lockById(first.getId())).thenReturn(Optional.of(first));
        when(repository.lockById(second.getId())).thenReturn(Optional.of(second));

        service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(first.getId(), second.getId()));

        assertEquals(2, transitionRows.rows().size());
        assertEquals(List.of(first.getId(), second.getId()),
                transitionRows.rows().stream().map(InventoryItemTransitionEntity::getItemId).toList());
        assertEquals(List.of(2, 1),
                transitionRows.rows().stream().map(InventoryItemTransitionEntity::getRemainingUsesAfter).toList());
    }

    @Test
    void aReservationThatFindsOneInvalidItemRecordsNothingForTheValidOnes() {
        InventoryItemEntity valid = equippedItem(ACCOUNT, 2);
        UUID unknown = UUID.randomUUID();
        when(repository.lockById(valid.getId())).thenReturn(Optional.of(valid));
        when(repository.lockById(unknown)).thenReturn(Optional.empty());

        assertThrows(ItemNotAvailableException.class,
                () -> service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(valid.getId(), unknown)));

        assertTrue(transitionRows.rows().isEmpty());
        assertEquals(ItemStatus.EQUIPPED, valid.getStatus());
    }

    @Test
    void anItemOfAnotherAccountIsNotReservedNorRecorded() {
        InventoryItemEntity foreign = equippedItem(OTHER, 2);
        when(repository.lockById(foreign.getId())).thenReturn(Optional.of(foreign));

        assertThrows(ItemNotAvailableException.class,
                () -> service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(foreign.getId())));

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void reservingTheSameIdTwiceInOneCallRecordsOneRow() {
        InventoryItemEntity item = equippedItem(ACCOUNT, 2);
        when(repository.lockById(item.getId())).thenReturn(Optional.of(item));

        service.reserveItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId(), item.getId()));

        assertEquals(1, transitionRows.rows().size());
    }

    @Test
    void releasingWhenNothingIsReservedRecordsNothing() {
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of());

        service.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE);

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void releasingSeveralItemsRecordsOneRowForEachOfThemWithTheAttempt() {
        InventoryItemEntity first = reservedItem(ACCOUNT, 2, CHALLENGE);
        InventoryItemEntity second = reservedItem(ACCOUNT, 1, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(first, second));

        service.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE);

        assertEquals(2, transitionRows.rows().size());
        assertTrue(transitionRows.rows().stream()
                .allMatch(row -> row.getTransitionType() == ItemTransitionType.RELEASED
                        && CHALLENGE.equals(row.getChallengeId()) && !row.isChargeSpent()));
    }

    @Test
    void resolvingRecordsAnItemTheAttemptDoesNotListAndOneItSpendsInTheSameClosure() {
        InventoryItemEntity spent = reservedItem(ACCOUNT, 3, CHALLENGE);
        InventoryItemEntity kept = reservedItem(ACCOUNT, 3, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(spent, kept));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(spent.getId()), "evt-1", "motor-test");

        assertEquals(2, transitionRows.rows().size());
        InventoryItemTransitionEntity rowOfSpent = rowOf(spent);
        InventoryItemTransitionEntity rowOfKept = rowOf(kept);
        assertTrue(rowOfSpent.isChargeSpent());
        assertEquals(2, rowOfSpent.getRemainingUsesAfter());
        assertFalse(rowOfKept.isChargeSpent());
        assertEquals(3, rowOfKept.getRemainingUsesAfter());
    }

    @Test
    void anIdListedByMotorThatIsNotReservedForTheAttemptGetsNoRow() {
        InventoryItemEntity reserved = reservedItem(ACCOUNT, 2, CHALLENGE);
        UUID listedButNotReserved = UUID.randomUUID();
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(reserved));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(listedButNotReserved), "evt-1",
                "motor-test");

        assertEquals(1, transitionRows.rows().size());
        assertEquals(reserved.getId(), transitionRows.rows().get(0).getItemId());
        assertFalse(transitionRows.rows().get(0).isChargeSpent());
    }

    @Test
    void resolvingWithNothingReservedRecordsNothing() {
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of());

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(UUID.randomUUID()), "evt-1",
                "motor-test");

        assertTrue(transitionRows.rows().isEmpty());
    }

    @Test
    void aFailureOfTheRegistryFailsTheWholeResolutionInsteadOfBeingSwallowed() {
        InventoryItemTransitionRepository failing = mock(InventoryItemTransitionRepository.class);
        when(failing.registerIfAbsent(any())).thenThrow(new IllegalStateException("insert failed"));
        InventoryItemServiceImpl withFailingRegistry = new InventoryItemServiceImpl(repository, accountPort,
                outboxPort, new MappersConfig().objectMapper(), new InventoryMetrics(meters), new AuditLogger(),
                revokedOrders, new InventoryItemTransitionServiceImpl(failing), CLOCK);
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        assertThrows(IllegalStateException.class, () -> withFailingRegistry.resolveReservedItemsForChallenge(
                ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-1", "motor-test"));
    }

    @Test
    void aFailureOfTheRegistryFailsTheReservationAndTheRelease() {
        InventoryItemTransitionRepository failing = mock(InventoryItemTransitionRepository.class);
        when(failing.registerIfAbsent(any())).thenThrow(new IllegalStateException("insert failed"));
        InventoryItemServiceImpl withFailingRegistry = new InventoryItemServiceImpl(repository, accountPort,
                outboxPort, new MappersConfig().objectMapper(), new InventoryMetrics(meters), new AuditLogger(),
                revokedOrders, new InventoryItemTransitionServiceImpl(failing), CLOCK);
        InventoryItemEntity equipped = equippedItem(ACCOUNT, 2);
        InventoryItemEntity reserved = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockById(equipped.getId())).thenReturn(Optional.of(equipped));
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(reserved));

        assertThrows(IllegalStateException.class, () -> withFailingRegistry.reserveItemsForChallenge(ACCOUNT,
                CHALLENGE, List.of(equipped.getId())));
        assertThrows(IllegalStateException.class,
                () -> withFailingRegistry.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE));
    }

    @Test
    void theLastChargeCountsAsConsumedAndAChargeThatLeavesMoreCountsAsAvailable() {
        InventoryItemEntity lastCharge = reservedItem(ACCOUNT, 1, CHALLENGE);
        InventoryItemEntity moreCharges = reservedItem(ACCOUNT, 2, CHALLENGE);
        InventoryItemEntity notListed = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(lastCharge, moreCharges, notListed));
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE,
                List.of(lastCharge.getId(), moreCharges.getId()), "evt-1", "motor-test");

        assertEquals(1, count(InventoryMetrics.CONSUMPTION, "consumed"));
        assertEquals(1, count(InventoryMetrics.CONSUMPTION, "available"));
    }

    @Test
    void anItemThatMotorDoesNotListSpendsNoChargeAndCountsNothing() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(), "evt-1", "motor-test");

        assertEquals(0, count(InventoryMetrics.CONSUMPTION, "consumed"));
        assertEquals(0, count(InventoryMetrics.CONSUMPTION, "available"));
    }

    private double count(String metric, String result) {
        return meters.get(metric).tag("result", result).counter().count();
    }

    @Test
    void resolveConsumesTheLastChargeAndPublishesItemConsumed() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 1, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-1", "motor-test");

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals(CHALLENGE, item.getConsumedChallengeId());
        assertNotNull(item.getConsumedDatetime());
        assertNull(item.getReservedChallengeId());
        ArgumentCaptor<OutboxMessage> captured = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captured.capture());
        assertEquals("ITEM_CONSUMED", captured.getValue().getEventType());
        assertEquals(InventoryEventIds.of("ITEM_CONSUMED", item.getId().toString(), CHALLENGE),
                captured.getValue().getEventId());
    }

    @Test
    void theLastChargeLeavesAnItemConsumedAuditLineWithItsProducerAndTheAttempt() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 1, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-9",
                    "motor-test");
            lines = captured.lines("ITEM_CONSUMED");
        }

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals("motor-test", fields.get("actor"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals(CHALLENGE, fields.get("reference"));
        assertEquals("evt-9", fields.get("eventId"));
        assertEquals(item.getId().toString(), fields.get("itemInstanceId"));
        assertEquals("0", fields.get("remainingUses"));
        assertEquals("CONSUMED", fields.get("itemStatus"));
    }

    @Test
    void aChargeThatLeavesMoreStillLeavesOneLineWithTheUsesThatRemain() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-9",
                    "motor-test");
            lines = captured.lines("ITEM_CONSUMED");
        }

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("1", fields.get("remainingUses"));
        assertEquals("EQUIPPED", fields.get("itemStatus"));
    }

    @Test
    void anItemMotorDidNotListLeavesNoConsumedLine() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        List<String> lines;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(), "evt-9", "motor-test");
            lines = captured.lines("ITEM_CONSUMED");
        }

        assertTrue(lines.isEmpty());
    }

    @Test
    void anIdMotorListedThatWasNotReservedLeavesAnActiveItemNotReservedLine() {
        InventoryItemEntity reserved = reservedItem(ACCOUNT, 2, CHALLENGE);
        UUID foreign = UUID.randomUUID();
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(reserved));

        List<String> notReserved;
        List<String> consumed;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(foreign), "evt-9", "motor-test");
            notReserved = captured.lines("ACTIVE_ITEM_NOT_RESERVED");
            consumed = captured.lines("ITEM_CONSUMED");
        }

        assertEquals(1, notReserved.size());
        Map<String, String> fields = AuditLogCapture.fields(notReserved.get(0));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals("motor-test", fields.get("actor"));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals(CHALLENGE, fields.get("reference"));
        assertEquals("evt-9", fields.get("eventId"));
        assertEquals(foreign.toString(), fields.get("itemInstanceId"));
        assertTrue(consumed.isEmpty(), "the reserved item was not listed: no charge is spent");
        assertEquals(ItemStatus.EQUIPPED, reserved.getStatus());
    }

    @Test
    void resolveReturnsToItsRowWhenChargesRemainAfterConsumption() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        try (LogCapture captured = LogCapture.start(InventoryItemServiceImpl.class, Level.ERROR)) {
            service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(item.getId()), "evt-1", "motor-test");

            // A healthy item raises no CRITICAL alarm.
            assertTrue(captured.messages().isEmpty());
        }

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(1, item.getRemainingUses());
        assertNull(item.getReservedChallengeId());
        verify(outboxPort, never()).append(any());
        verify(accountPort, never()).findByAccountId(any());
    }

    @Test
    void resolveReturnsUnconsumedItemsToTheirRowWithoutDecrementingCharges() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(), "evt-1", "motor-test");

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(2, item.getRemainingUses());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void resolveIgnoresAConsumedIdThatIsNotAmongTheReservedItems() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        service.resolveReservedItemsForChallenge(ACCOUNT, CHALLENGE, List.of(UUID.randomUUID()), "evt-1", "motor-test");

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(2, item.getRemainingUses());
    }

    @Test
    void resolveRejectsANullAccountId() {
        assertThrows(IllegalArgumentException.class,
                () -> service.resolveReservedItemsForChallenge(null, CHALLENGE, List.of(), "evt-1", "motor-test"));
        verify(repository, never()).lockByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    @Test
    void releaseReturnsReservedItemsToTheirRowWithoutDecrementingCharges() {
        InventoryItemEntity item = reservedItem(ACCOUNT, 2, CHALLENGE);
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        List<UUID> released = service.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE);

        assertEquals(List.of(item.getId()), released);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(2, item.getRemainingUses());
        assertNull(item.getReservedChallengeId());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void releaseReturnsAnEmptyListWhenNothingIsReserved() {
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of());

        assertTrue(service.releaseReservedItemsForChallenge(ACCOUNT, CHALLENGE).isEmpty());
    }

    @Test
    void releaseRejectsANullAccountId() {
        assertThrows(IllegalArgumentException.class,
                () -> service.releaseReservedItemsForChallenge(null, CHALLENGE));
        verify(repository, never()).lockByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    @Test
    void anyIsShieldIsTrueWhenAConsumedIdIsAReservedShieldOfTheAccount() {
        InventoryItemEntity shield = reservedItem(ACCOUNT, 1, CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(shield));

        assertTrue(service.anyIsShield(ACCOUNT, CHALLENGE, List.of(shield.getId())));
    }

    @Test
    void anyIsShieldIgnoresAnIdThatIsNotReservedByThisAccountAndChallenge() {
        InventoryItemEntity ownShield = reservedItem(ACCOUNT, 1, CHALLENGE);
        InventoryItemEntity foreignShield = reservedItem(OTHER, 1, CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(ownShield));

        assertFalse(service.anyIsShield(ACCOUNT, CHALLENGE, List.of(foreignShield.getId())));
    }

    @Test
    void anyIsShieldIsFalseWhenTheReservedItemIsNotAShield() {
        InventoryItemEntity booster = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-2", "Booster", "BOOSTER", "BOOST_COINS", ApplicableChallengeScope.ALL, "ord-2", 1, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
        booster.equip(EquipmentRow.PRACTICAL);
        booster.reserve(CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(booster));

        assertFalse(service.anyIsShield(ACCOUNT, CHALLENGE, List.of(booster.getId())));
    }

    @Test
    void anyIsShieldIsFalseWithoutConsumedIdsAndNeverQueries() {
        assertFalse(service.anyIsShield(ACCOUNT, CHALLENGE, List.of()));
        assertFalse(service.anyIsShield(ACCOUNT, CHALLENGE, null));
        verify(repository, never()).findByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    @Test
    void findReservedShieldsReturnsOnlyTheListedReservedShields() {
        InventoryItemEntity shield = reservedItem(ACCOUNT, 1, CHALLENGE);
        InventoryItemEntity unlistedShield = reservedItem(ACCOUNT, 1, CHALLENGE);
        InventoryItemEntity booster = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-2", "Booster", "BOOSTER", "BOOST_COINS", ApplicableChallengeScope.ALL, "ord-2", 1, null, null, null, InventoryItemFixtures.BOOST_MULTIPLIER, true));
        booster.equip(EquipmentRow.PRACTICAL);
        booster.reserve(CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(shield, unlistedShield, booster));

        assertEquals(List.of(shield.getId()),
                service.findReservedShields(ACCOUNT, CHALLENGE, List.of(shield.getId(), booster.getId())));
    }

    @Test
    void findReservedShieldsIgnoresAnIdThatIsNotReservedByThisAccountAndChallenge() {
        InventoryItemEntity ownShield = reservedItem(ACCOUNT, 1, CHALLENGE);
        InventoryItemEntity foreignShield = reservedItem(OTHER, 1, CHALLENGE);
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(ownShield));

        assertTrue(service.findReservedShields(ACCOUNT, CHALLENGE, List.of(foreignShield.getId())).isEmpty());
    }

    @Test
    void findReservedShieldsIsEmptyWithoutIdsAndNeverQueries() {
        assertTrue(service.findReservedShields(ACCOUNT, CHALLENGE, List.of()).isEmpty());
        assertTrue(service.findReservedShields(ACCOUNT, CHALLENGE, null).isEmpty());
        verify(repository, never()).findByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    // ---- consumption rule of a boost (tpi-accounting#148) -------------------------------------------

    @Test
    void creditItemStoresTheConsumptionRuleThatMercadoSends() {
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(new InventoryAccountHandleStub(ACCOUNT, STUDENT,
                COHORT, true));

        service.creditItem("evt-1", boost("CONSUME_ON_PASS_ONLY"));

        ArgumentCaptor<InventoryItemEntity> inserted = ArgumentCaptor.forClass(InventoryItemEntity.class);
        verify(repository).insert(inserted.capture());
        assertEquals(ConsumptionRule.CONSUME_ON_PASS_ONLY, inserted.getValue().getConsumptionRule());
    }

    @Test
    void creditItemWithoutAConsumptionRuleStoresNoneAndItReadsAsAlwaysConsume() {
        when(accountPort.lockByKey(STUDENT, COHORT)).thenReturn(new InventoryAccountHandleStub(ACCOUNT, STUDENT,
                COHORT, true));

        service.creditItem("evt-1", boost(null));

        ArgumentCaptor<InventoryItemEntity> inserted = ArgumentCaptor.forClass(InventoryItemEntity.class);
        verify(repository).insert(inserted.capture());
        assertNull(inserted.getValue().getConsumptionRule());
        assertEquals(ConsumptionRule.ALWAYS_CONSUME,
                ConsumptionRule.orDefault(inserted.getValue().getConsumptionRule()));
    }

    @Test
    void findReservedPassOnlyItemsReturnsOnlyTheListedPassOnlyItemsAndNeverAShield() {
        InventoryItemEntity passOnly = reservedBoost(ConsumptionRule.CONSUME_ON_PASS_ONLY, "BOOST_COINS");
        InventoryItemEntity always = reservedBoost(ConsumptionRule.ALWAYS_CONSUME, "BOOST_COINS");
        InventoryItemEntity withoutRule = reservedBoost(null, "BOOST_XP");
        InventoryItemEntity passOnlyShield = reservedBoost(ConsumptionRule.CONSUME_ON_PASS_ONLY, "ABSORB_FAILURE");
        InventoryItemEntity unlisted = reservedBoost(ConsumptionRule.CONSUME_ON_PASS_ONLY, "BOOST_XP");
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(passOnly, always, withoutRule, passOnlyShield, unlisted));

        assertEquals(List.of(passOnly.getId()), service.findReservedPassOnlyItems(ACCOUNT, CHALLENGE,
                List.of(passOnly.getId(), always.getId(), withoutRule.getId(), passOnlyShield.getId())));
    }

    @Test
    void findReservedPassOnlyItemsIsEmptyWithoutIdsAndNeverQueries() {
        assertTrue(service.findReservedPassOnlyItems(ACCOUNT, CHALLENGE, List.of()).isEmpty());
        assertTrue(service.findReservedPassOnlyItems(ACCOUNT, CHALLENGE, null).isEmpty());
        verify(repository, never()).findByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    private static ItemConfirmed boost(String consumptionRule) {
        return new ItemConfirmed(STUDENT, COHORT, "ord-1", "cat-9", "Boost", "BOOST_COINS", "BOOST_COINS", 3,
                "ALL", null, null, consumptionRule == null ? null : JsonNodeFactory.instance.textNode(consumptionRule), InventoryItemFixtures.factorNodeFor("BOOST_COINS"), null, BooleanNode.TRUE);
    }

    private static InventoryItemEntity reservedBoost(ConsumptionRule rule, String itemEffect) {
        InventoryItemEntity item = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-4", "Boost", "BOOST_COINS", itemEffect, ApplicableChallengeScope.ALL, "ord-4", 2, null, null, rule, InventoryItemFixtures.factorFor(itemEffect), true));
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve(CHALLENGE);
        return item;
    }

    // ---- the shield is detected by its effect, like Motor does, never by the item type ------------

    @Test
    void anItemOfAnotherTypeWithTheAbsorbFailureEffectIsAShield() {
        InventoryItemEntity item = reservedWith("PROTECTION", "ABSORB_FAILURE");
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        assertTrue(service.anyIsShield(ACCOUNT, CHALLENGE, List.of(item.getId())));
        assertEquals(List.of(item.getId()),
                service.findReservedShields(ACCOUNT, CHALLENGE, List.of(item.getId())));
    }

    @Test
    void anItemOfTypeShieldWithAnotherEffectIsNotAShield() {
        InventoryItemEntity item = reservedWith("SHIELD", "BOOST_COINS");
        when(repository.findByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, CHALLENGE, ItemStatus.RESERVED))
                .thenReturn(List.of(item));

        assertFalse(service.anyIsShield(ACCOUNT, CHALLENGE, List.of(item.getId())));
        assertTrue(service.findReservedShields(ACCOUNT, CHALLENGE, List.of(item.getId())).isEmpty());
    }

    private static InventoryItemEntity reservedWith(String itemType, String itemEffect) {
        InventoryItemEntity item = InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot("cat-3", "Item", itemType, itemEffect, ApplicableChallengeScope.ALL, "ord-3", 1, null, null, null, InventoryItemFixtures.factorFor(itemEffect), true));
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve(CHALLENGE);
        return item;
    }

    private static InventoryItemEntity available(UUID accountId, int maxCharges) {
        return InventoryItemEntity.create(accountId, "system",
                new ItemSnapshot("cat-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-1", maxCharges, null, null, null, null, true));
    }

    private InventoryItemTransitionEntity rowOf(InventoryItemEntity item) {
        return transitionRows.rows().stream()
                .filter(row -> row.getItemId().equals(item.getId()))
                .findFirst()
                .orElseThrow();
    }

    private static InventoryItemEntity equippedItem(UUID accountId, int maxCharges) {
        InventoryItemEntity item = available(accountId, maxCharges);
        item.equip(EquipmentRow.PRACTICAL);
        return item;
    }

    private static InventoryItemEntity reservedItem(UUID accountId, int maxCharges, String challengeId) {
        InventoryItemEntity item = equippedItem(accountId, maxCharges);
        item.reserve(challengeId);
        return item;
    }
}
