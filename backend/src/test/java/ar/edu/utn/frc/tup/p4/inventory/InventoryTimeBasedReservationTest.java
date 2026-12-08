package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSelectionResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.RevokedOrderRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransactionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemTransitionServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort.PurchaseStatus;
import ar.edu.utn.frc.tup.p4.support.InMemoryItemTransitions;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * A time based boost (tpi-accounting#447, PR B): the validity window decides
 * whether it enters a reservation, how an attempt closes it (D5), whether it
 * can be equipped (D7) and what ITEM_CONSUMED says. The clock is fixed.
 * Known limit (D6): a time based item reserved by an open attempt does not
 * serve another open one.
 */
class InventoryTimeBasedReservationTest {

    private static final Instant NOW = Instant.parse("2026-11-05T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";
    private static final String ATTEMPT = "attempt-1";
    private static final String EFFECT = "BOOST_XP";

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
    private final OutboxEventPort outboxPort = mock(OutboxEventPort.class);
    private final InMemoryItemTransitions transitionRows = new InMemoryItemTransitions();
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final InventoryItemServiceImpl service = new InventoryItemServiceImpl(repository, accountPort,
            outboxPort, mapper, new InventoryMetrics(new SimpleMeterRegistry()), new AuditLogger(),
            mock(RevokedOrderRepository.class), new InventoryItemTransitionServiceImpl(transitionRows), CLOCK);
    private final InventoryItemTransactionServiceImpl equipService = new InventoryItemTransactionServiceImpl(
            repository, accountPort, mapper, new InventoryMetrics(new SimpleMeterRegistry()),
            (accountId, orderId) -> PurchaseStatus.CONFIRMED, CLOCK);

    // ------------------------------------------------------------------ entity

    @Test
    void anItemHasEndedFromTheInstantItsEndIsNotAfterNow() {
        assertFalse(ttl("a", NOW.plusNanos(1), EquipmentRow.PRACTICAL).isExpiredAt(NOW));
        assertTrue(ttl("b", NOW, EquipmentRow.PRACTICAL).isExpiredAt(NOW), "the end instant itself is expired");
        assertTrue(ttl("c", NOW.minusSeconds(1), EquipmentRow.PRACTICAL).isExpiredAt(NOW));
        assertFalse(withCharges("d", 1, EquipmentRow.PRACTICAL).isExpiredAt(NOW.plusSeconds(1_000_000_000L)),
                "an item with charges never expires");
    }

    @Test
    void closingAValidTimeBasedItemSpendsNoChargeEvenIfTheClosureListsIt() {
        InventoryItemEntity item = reservedTtl("a", NOW.plusSeconds(60));

        boolean consumed = item.resolve(ATTEMPT, true, NOW);

        assertFalse(consumed);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertEquals(EquipmentRow.PRACTICAL, item.getEquippedRow());
        assertNull(item.getRemainingUses());
        assertNull(item.getReservedChallengeId());
    }

    @Test
    void closingAnEndedTimeBasedItemConsumesItAtTheClockOfTheClosure() {
        InventoryItemEntity item = reservedTtl("a", NOW.minusSeconds(60));

        boolean consumed = item.resolve(ATTEMPT, false, NOW);

        assertTrue(consumed);
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals(ATTEMPT, item.getConsumedChallengeId());
        assertEquals(NOW, item.getConsumedDatetime());
        assertNull(item.getEquippedRow());
        assertNull(item.getRemainingUses());
    }

    // --------------------------------------------------------------- reservation

    @Test
    void aValidTimeBasedItemIsReservedAndAnEndedOneIsNot() {
        InventoryItemEntity valid = ttl("valid", NOW.plusSeconds(1), EquipmentRow.PRACTICAL);
        InventoryItemEntity ended = ttl("ended", NOW.minusSeconds(1), EquipmentRow.PRACTICAL, "BOOST_COINS");
        InventoryItemEntity atTheBoundary = ttl("edge", NOW, EquipmentRow.PRACTICAL, "BOOST_OTHER");
        stubEquipped(valid, ended, atTheBoundary);

        List<UUID> preview = reservedIdsOf(valid, ended, atTheBoundary);

        assertEquals(List.of(valid.getId()), preview, "ended and boundary items are left out");
    }

    @Test
    void aValidEquippedTimeBasedItemIsReservedByTheChallenge() {
        InventoryItemEntity valid = ttl("valid", NOW.plusSeconds(60), EquipmentRow.PRACTICAL);
        stubEquipped(valid);
        when(repository.lockById(valid.getId())).thenReturn(Optional.of(valid));

        List<ReservedItem> reserved = service.reserveApplicableItemsForChallenge(ACCOUNT, ATTEMPT, "PRACTICAL",
                ItemSelectionFilter.none(), false);

        assertEquals(List.of(valid.getId()), reserved.stream().map(ReservedItem::itemInstanceId).toList());
        assertEquals(ItemStatus.RESERVED, valid.getStatus());
        assertEquals(ATTEMPT, valid.getReservedChallengeId());
    }

    @Test
    void aTimeBasedItemReservedByAnOpenAttemptIsNotTakenByASecondOne() {
        InventoryItemEntity valid = reservedTtl("valid", NOW.plusSeconds(60));
        stubEquipped(valid);

        List<ReservedItem> second = service.reserveApplicableItemsForChallenge(ACCOUNT, "attempt-2", "PRACTICAL",
                ItemSelectionFilter.none(), false);

        assertTrue(second.isEmpty(), "D6: it stays with the first attempt until that one closes");
        assertEquals(ATTEMPT, valid.getReservedChallengeId());
    }

    @Test
    void withTheSameCreationInstantAnItemWithChargesBeatsATimeBasedOneOfTheSameEffect() {
        Instant created = NOW.minusSeconds(600);
        InventoryItemEntity timeBased = ttl("ttl", NOW.plusSeconds(60), EquipmentRow.PRACTICAL);
        InventoryItemEntity charged = withCharges("charged", 2, EquipmentRow.PRACTICAL);
        ReflectionTestUtils.setField(timeBased, "createdDatetime", created);
        ReflectionTestUtils.setField(charged, "createdDatetime", created);
        stubEquipped(timeBased, charged);

        List<UUID> preview = reservedIdsOf(timeBased, charged);

        assertEquals(List.of(charged.getId()), preview, "S3: no charges counts as the most, so it goes last");
    }

    @Test
    void anOlderTimeBasedItemStillWinsOverANewerOneWithCharges() {
        InventoryItemEntity timeBased = ttl("ttl", NOW.plusSeconds(60), EquipmentRow.PRACTICAL);
        InventoryItemEntity charged = withCharges("charged", 2, EquipmentRow.PRACTICAL);
        ReflectionTestUtils.setField(timeBased, "createdDatetime", NOW.minusSeconds(900));
        ReflectionTestUtils.setField(charged, "createdDatetime", NOW.minusSeconds(600));
        stubEquipped(timeBased, charged);

        List<UUID> preview = reservedIdsOf(timeBased, charged);

        assertEquals(List.of(timeBased.getId()), preview, "the creation date still decides first");
    }

    // The ids a reservation takes from the equipped items, in the order it picks them.
    private List<UUID> reservedIdsOf(InventoryItemEntity... items) {
        for (InventoryItemEntity item : items) {
            when(repository.lockById(item.getId())).thenReturn(Optional.of(item));
        }
        return service.reserveApplicableItemsForChallenge(ACCOUNT, ATTEMPT, "PRACTICAL",
                ItemSelectionFilter.none(), false).stream().map(ReservedItem::itemInstanceId).toList();
    }

    // ------------------------------------------------------------------ closure

    @Test
    void closingAValidTimeBasedItemWritesAResolvedRowWithoutChargeAndPublishesNothing() {
        InventoryItemEntity item = reservedTtl("a", NOW.plusSeconds(60));
        stubReserved(item);

        service.resolveReservedItemsForChallenge(ACCOUNT, ATTEMPT, List.of(item.getId()), "evt-1", "motor-test");

        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RESOLVED, row.getTransitionType());
        assertEquals(ItemStatus.EQUIPPED, row.getToStatus());
        assertFalse(row.isChargeSpent(), "a time based item never spends a charge, even if Motor lists it");
        assertNull(row.getRemainingUsesAfter());
        verifyNoInteractions(outboxPort);
    }

    @Test
    void closingAnEndedTimeBasedItemConsumesItAndPublishesItemConsumedAsExpired() throws Exception {
        InventoryItemEntity item = reservedTtl("a", NOW.minusSeconds(1));
        stubReserved(item);
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        service.resolveReservedItemsForChallenge(ACCOUNT, ATTEMPT, List.of(), "evt-1", "motor-test");

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        InventoryItemTransitionEntity row = transitionRows.rows().get(0);
        assertEquals(ItemTransitionType.RESOLVED, row.getTransitionType());
        assertEquals(ItemStatus.CONSUMED, row.getToStatus());
        assertFalse(row.isChargeSpent());
        assertNull(row.getRemainingUsesAfter());
        JsonNode payload = publishedConsumed();
        assertEquals("EXPIRED", payload.get("reason").asText());
        assertEquals(ATTEMPT, payload.get("challenge_id").asText());
        assertEquals(item.getId().toString(), payload.get("item_instance_id").asText());
    }

    @Test
    void theLastChargeOfAnItemWithChargesStillPublishesChargesExhausted() throws Exception {
        InventoryItemEntity item = withCharges("a", 1, EquipmentRow.PRACTICAL);
        item.reserve(ATTEMPT);
        stubReserved(item);
        when(accountPort.findByAccountId(ACCOUNT))
                .thenReturn(Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true)));

        service.resolveReservedItemsForChallenge(ACCOUNT, ATTEMPT, List.of(item.getId()), "evt-1", "motor-test");

        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals("CHARGES_EXHAUSTED", publishedConsumed().get("reason").asText());
    }

    @Test
    void releasingTheReservationReturnsAnEndedTimeBasedItemToItsRow() {
        InventoryItemEntity item = reservedTtl("a", NOW.minusSeconds(600));
        stubReserved(item);

        List<UUID> released = service.releaseReservedItemsForChallenge(ACCOUNT, ATTEMPT);

        assertEquals(List.of(item.getId()), released);
        assertEquals(ItemStatus.EQUIPPED, item.getStatus(), "the expiry job (PR C) consumes it later");
        assertEquals(ItemTransitionType.RELEASED, transitionRows.rows().get(0).getTransitionType());
        verifyNoInteractions(outboxPort);
    }

    // ---------------------------------------------------------------------- D7

    @Test
    void theSelectionRejectsAnEndedTimeBasedItemAndEquipsAValidOne() {
        lockAccount();
        InventoryItemEntity ended = availableTtl("ended", NOW.minusSeconds(1), "BOOST_COINS");
        InventoryItemEntity atTheBoundary = availableTtl("edge", NOW, "BOOST_OTHER");
        InventoryItemEntity valid = availableTtl("valid", NOW.plusSeconds(1), EFFECT);
        when(repository.lockByAccountId(ACCOUNT)).thenReturn(List.of(ended, atTheBoundary, valid));

        EquipSelectionResult result = equipService.replaceEquippedSelection(STUDENT, COHORT, List.of(
                new EquipSelectionItem(ended.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(atTheBoundary.getId(), EquipmentRow.PRACTICAL),
                new EquipSelectionItem(valid.getId(), EquipmentRow.PRACTICAL)));

        assertEquals(ItemStatus.AVAILABLE, ended.getStatus());
        assertEquals(ItemStatus.AVAILABLE, atTheBoundary.getStatus());
        assertEquals(ItemStatus.EQUIPPED, valid.getStatus());
        assertEquals(List.of(ItemRejectionReason.ITEM_EXPIRED, ItemRejectionReason.ITEM_EXPIRED),
                result.rejected().stream().map(rejected -> rejected.reason()).toList());
    }

    @Test
    void theEquipCommandRejectsAnEndedTimeBasedItemWithTheNewReason() {
        lockAccount();
        InventoryItemEntity ended = availableTtl("ended", NOW.minusSeconds(1), EFFECT);
        when(repository.lockById(ended.getId())).thenReturn(Optional.of(ended));

        EquipResult result = equipService.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(ended.getId()), EquipmentRow.PRACTICAL));

        assertTrue(result.equipped().isEmpty());
        assertEquals(ItemRejectionReason.ITEM_EXPIRED, result.rejected().get(0).reason());
        assertEquals(ItemStatus.AVAILABLE, ended.getStatus());
    }

    @Test
    void unequippingAnEndedTimeBasedItemIsNotBlocked() {
        lockAccount();
        InventoryItemEntity ended = ttl("ended", NOW.minusSeconds(1), EquipmentRow.PRACTICAL);
        when(repository.lockById(ended.getId())).thenReturn(Optional.of(ended));

        EquipResult result = equipService.unequipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(ended.getId()), null));

        assertEquals(List.of(ended.getId()), result.equipped());
        assertEquals(ItemStatus.AVAILABLE, ended.getStatus());
    }

    @Test
    void aValidEquippedTimeBasedItemKeepsOccupyingItsEffectInTheRow() {
        lockAccount();
        InventoryItemEntity ttl = ttl("ttl", NOW.plusSeconds(60), EquipmentRow.PRACTICAL);
        InventoryItemEntity charged = withChargesAvailable("charged", 2);
        when(repository.findByAccountIdAndStatusIn(ACCOUNT, Set.of(ItemStatus.EQUIPPED, ItemStatus.RESERVED)))
                .thenReturn(List.of(ttl));
        when(repository.lockById(charged.getId())).thenReturn(Optional.of(charged));

        EquipResult result = equipService.equipItems("evt-1", new ItemEquipRequested(STUDENT, COHORT,
                List.of(charged.getId()), EquipmentRow.PRACTICAL));

        assertEquals(ItemRejectionReason.DUPLICATE_EFFECT_IN_ROW, result.rejected().get(0).reason());
        assertEquals(ItemStatus.AVAILABLE, charged.getStatus());
    }

    // ------------------------------------------------------------------ helpers

    private JsonNode publishedConsumed() throws Exception {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captor.capture());
        assertEquals("ITEM_CONSUMED", captor.getValue().getEventType());
        return mapper.readTree(captor.getValue().getPayload());
    }

    private void lockAccount() {
        when(accountPort.lockByKey(STUDENT, COHORT))
                .thenReturn(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COHORT, true));
    }

    private void stubEquipped(InventoryItemEntity... items) {
        when(repository.findByAccountIdAndStatusIn(ACCOUNT, Set.of(ItemStatus.EQUIPPED)))
                .thenAnswer(invocation -> List.of(items).stream()
                        .filter(item -> item.getStatus() == ItemStatus.EQUIPPED).toList());
    }

    private void stubReserved(InventoryItemEntity... items) {
        when(repository.lockByAccountIdAndReservedChallengeIdAndStatus(ACCOUNT, ATTEMPT, ItemStatus.RESERVED))
                .thenReturn(List.of(items));
    }

    private static InventoryItemEntity reservedTtl(String catalogId, Instant end) {
        InventoryItemEntity item = ttl(catalogId, end, EquipmentRow.PRACTICAL);
        item.reserve(ATTEMPT);
        return item;
    }

    private static InventoryItemEntity ttl(String catalogId, Instant end, EquipmentRow row) {
        return ttl(catalogId, end, row, EFFECT);
    }

    private static InventoryItemEntity ttl(String catalogId, Instant end, EquipmentRow row, String effect) {
        InventoryItemEntity item = availableTtl(catalogId, end, effect);
        item.equip(row);
        return item;
    }

    // expires_datetime is set when the row is persisted, so a unit test sets it.
    private static InventoryItemEntity availableTtl(String catalogId, Instant end, String effect) {
        InventoryItemEntity item = InventoryItemEntity.createTimeBased(ACCOUNT, "system",
                new ItemSnapshot(catalogId, "Boost", effect, effect, ApplicableChallengeScope.ALL, "order-" + catalogId,
                        null, null, null, null, InventoryItemFixtures.factorFor(effect), true), 60);
        ReflectionTestUtils.setField(item, "expiresAt", end);
        return item;
    }

    private static InventoryItemEntity withCharges(String catalogId, int charges, EquipmentRow row) {
        InventoryItemEntity item = withChargesAvailable(catalogId, charges, ApplicableChallengeScope.ALL);
        item.equip(row);
        return item;
    }

    private static InventoryItemEntity withChargesAvailable(String catalogId, int charges) {
        return withChargesAvailable(catalogId, charges, ApplicableChallengeScope.ALL);
    }

    private static InventoryItemEntity withChargesAvailable(String catalogId, int charges,
            ApplicableChallengeScope scope) {
        return InventoryItemEntity.create(ACCOUNT, "system",
                new ItemSnapshot(catalogId, "Boost", EFFECT, EFFECT, scope, "order-" + catalogId,
                        charges, null, null, null, InventoryItemFixtures.factorFor(EFFECT), true));
    }
}
