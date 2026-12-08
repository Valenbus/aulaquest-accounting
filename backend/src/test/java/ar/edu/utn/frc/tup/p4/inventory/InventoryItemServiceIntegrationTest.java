package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipResult;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ReservedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.listeners.inventory.ItemConfirmedInboundHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemView;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryItemServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.InventoryPersistenceConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryAccountPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryIdempotencyPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryOutboxPort;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 + in-memory ports: transactional flows of creation and equip. */
@SpringJUnitConfig(classes = {InventoryPersistenceConfiguration.class, InventoryWriteIntegrationConfiguration.class})
class InventoryItemServiceIntegrationTest {

    private static final String STUDENT = "student-1";
    private static final String COHORT = "cohort-1";
    /** Placeholder catalog item with a single charge. */
    private static final String SINGLE_CHARGE_ITEM = "ITEM-PLACEHOLDER-1";

    private final InventoryItemService itemService;
    private final InventoryAccountLifecycleService lifecycleService;
    private final InventoryItemTransactionService transactionService;
    private final ItemConfirmedHandler confirmedHandler;
    private final InventoryItemRepository repository;
    private final TestInventoryAccountPort accountPort;
    private final TestInventoryOutboxPort outboxPort;
    private final TestInventoryIdempotencyPort idempotencyPort;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    private UUID accountId;

    @Autowired
    InventoryItemServiceIntegrationTest(InventoryItemService itemService,
                                        InventoryAccountLifecycleService lifecycleService,
                                        InventoryItemTransactionService transactionService,
                                        ItemConfirmedHandler confirmedHandler, InventoryItemRepository repository,
                                        TestInventoryAccountPort accountPort, TestInventoryOutboxPort outboxPort,
                                        TestInventoryIdempotencyPort idempotencyPort,
                                        PlatformTransactionManager manager, DataSource dataSource,
                                        ObjectMapper objectMapper) {
        this.itemService = itemService;
        this.lifecycleService = lifecycleService;
        this.transactionService = transactionService;
        this.confirmedHandler = confirmedHandler;
        this.repository = repository;
        this.accountPort = accountPort;
        this.outboxPort = outboxPort;
        this.idempotencyPort = idempotencyPort;
        this.transaction = new TransactionTemplate(manager);
        // Same isolation as the handlers that join it (ItemConfirmedHandlerImpl, equip):
        // a participating READ COMMITTED transaction is rejected inside a default one.
        this.transaction.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.jdbc = new JdbcTemplate(dataSource);
        this.objectMapper = objectMapper;
    }

    @BeforeEach
    void cleanUpAndSeedAccount() {
        jdbc.update("delete from inventory_items");
        jdbc.update("delete from student_accounts");
        outboxPort.reset();
        idempotencyPort.clear();
        accountId = UUID.randomUUID();
        accountPort.seed(accountId, STUDENT, COHORT, true);
        jdbc.update("insert into student_accounts (id) values (?)", accountId);
    }

    @Test
    void creditItemPersistsAndEmitsCredited() {
        UUID id = transaction.execute(status -> createItemInstance(itemService, "evt-1", confirmed())
                .getId());

        InventoryItemEntity item = repository.findById(id).orElseThrow();
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals(accountId, item.getAccountId());
        List<OutboxMessage> messages = outboxPort.messages();
        assertEquals(1, messages.size());
        assertEquals("ITEM_CREDITED", messages.get(0).getEventType());
    }

    @Test
    void outboxFailureRollsBackTheCreatedItem() {
        outboxPort.failOnAppend(true);
        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                createItemInstance(itemService, "evt-1", confirmed())));
        outboxPort.failOnAppend(false);
        assertEquals(0, countItems());
    }

    @Test
    void aConfirmedPurchaseLeavesOneAuditLineAfterTheCommitAndADuplicateLeavesNoSecondOne() {
        ItemConfirmed confirmed = confirmed();

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                    "tema-09-mercado", confirmed));
            transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                    "tema-09-mercado", confirmed));
            logged = captured.lines("ITEM_CREDITED");
        }

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("tema-09-mercado", fields.get("actor"));
        assertEquals(accountId.toString(), fields.get("accountId"));
        assertEquals("evt-1", fields.get("eventId"));
        assertEquals(1, countItems());
    }

    @Test
    void aCreditRolledBackByTheOutboxLeavesNoAuditLine() {
        outboxPort.failOnAppend(true);

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status ->
                    confirmedHandler.handle("evt-1", "ITEM_CONFIRMED", "tema-09-mercado", confirmed())));
            logged = captured.lines("ITEM_CREDITED");
        }
        outboxPort.failOnAppend(false);

        assertTrue(logged.isEmpty());
        assertEquals(0, countItems());
    }

    @Test
    void equipItemsTransitionsAndBuildsTheResultEvent() {
        UUID id = transaction.execute(status -> createItemInstance(itemService, "evt-1", confirmed())
                .getId());
        EquipResult result = transaction.execute(status -> transactionService.equipItems("evt-2",
                new ItemEquipRequested(STUDENT, COHORT, List.of(id), EquipmentRow.PRACTICAL)));

        assertEquals(List.of(id), result.equipped());
        assertEquals(ItemStatus.EQUIPPED, repository.findById(id).orElseThrow().getStatus());
        // The service only builds the result event: the command handler writes it to the outbox.
        assertEquals("ITEM_EQUIP_RESULT", result.reply().getEventType());
        assertTrue(outboxPort.messages().stream()
                .noneMatch(message -> "ITEM_EQUIP_RESULT".equals(message.getEventType())));
    }

    @Test
    void aUuidOrderIdFromMercadoIsStoredAsTextAndEchoedInTheCreditedEvent() throws Exception {
        // Mercado confirmed in tpi-market#209 that the order_id is the UUID of the order.
        String order = UUID.randomUUID().toString();
        String payload = "{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COHORT + "\",\"order_id\":\""
                + order + "\","
                + "\"catalog_item_id\":\"" + SINGLE_CHARGE_ITEM + "\",\"item_name\":\"Shield\",\"item_type\":\"SHIELD\","
                + "\"effect\":\"ABSORB_FAILURE\",\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":1}";
        InboundEvent event = new InboundEvent("market.events", STUDENT + ":" + COHORT, "evt-1", "ITEM_CONFIRMED",
                "tema-09-market-service", "2026-10-09T12:00:00Z", objectMapper.readTree(payload));

        transaction.executeWithoutResult(status ->
                new ItemConfirmedInboundHandler(confirmedHandler, org.mockito.Mockito.mock(ItemCreditFailureReporter.class), objectMapper).handle(event));

        InventoryItemEntity item = repository.findById(UUID.fromString(
                jdbc.queryForObject("select id from inventory_items", String.class))).orElseThrow();
        assertEquals(order, item.getOrderId());
        List<OutboxMessage> messages = outboxPort.messages();
        assertEquals(1, messages.size());
        assertEquals("ITEM_CREDITED", messages.get(0).getEventType());
        ItemCreditedPayload credited = objectMapper.readValue(messages.get(0).getPayload(), ItemCreditedPayload.class);
        assertEquals(order, credited.sourceReferenceId());
        assertEquals(item.getId(), credited.itemInstanceId());
    }

    @Test
    void theIconChosenInMercadoIsStoredWithTheItemAndReturnedByTheInventoryQuery() throws Exception {
        // tpi-accounting#390: Mercado sends the shape and color the professor chose for the offer.
        creditFromMercado("\"icon_shape\":4,\"icon_variant\":\"amethyst\"");

        InventoryItemEntity item = repository.findById(UUID.fromString(
                jdbc.queryForObject("select id from inventory_items", String.class))).orElseThrow();
        assertEquals(4, item.getIconShape());
        assertEquals("amethyst", item.getIconVariant());
        InventoryItemView view = repository.findViewsByAccountId(item.getAccountId()).get(0);
        assertEquals(4, view.iconShape());
        assertEquals("amethyst", view.iconVariant());
    }

    @Test
    void anIconThatCannotBeUsedIsDroppedAndTheItemIsCreditedAllTheSame() throws Exception {
        // A shield has four shapes and "pink" is not a UI kit color: a cosmetic value never blocks a paid item.
        creditFromMercado("\"icon_shape\":\"5\",\"icon_variant\":\"pink\"");

        InventoryItemEntity item = repository.findById(UUID.fromString(
                jdbc.queryForObject("select id from inventory_items", String.class))).orElseThrow();
        assertNull(item.getIconShape());
        assertNull(item.getIconVariant());
        assertEquals(ItemStatus.AVAILABLE, item.getStatus());
        assertEquals("ITEM_CREDITED", outboxPort.messages().get(0).getEventType());
    }

    private void creditFromMercado(String iconFields) throws Exception {
        String payload = "{\"student_id\":\"" + STUDENT + "\",\"course_id\":\"" + COHORT + "\",\"order_id\":\""
                + UUID.randomUUID() + "\",\"catalog_item_id\":\"" + SINGLE_CHARGE_ITEM
                + "\",\"item_name\":\"Shield\",\"item_type\":\"SHIELD\",\"effect\":\"ABSORB_FAILURE\","
                + "\"applicable_challenge_scope\":\"ALL\",\"usable_in_exams\":true,\"max_charges\":1," + iconFields + "}";
        InboundEvent event = new InboundEvent("market.events", STUDENT + ":" + COHORT, "evt-icon", "ITEM_CONFIRMED",
                "tema-09-market-service", "2026-10-25T12:00:00Z", objectMapper.readTree(payload));
        transaction.executeWithoutResult(status ->
                new ItemConfirmedInboundHandler(confirmedHandler, org.mockito.Mockito.mock(ItemCreditFailureReporter.class), objectMapper).handle(event));
    }

    @Test
    void aRepeatedOrderWithAnotherEventIdCreatesNoSecondInstanceAndAnswersWithTheSameCredited() throws Exception {
        ItemConfirmed confirmed = confirmed();
        transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                "tema-09-mercado", confirmed));
        transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-2", "ITEM_CONFIRMED",
                "tema-09-mercado", confirmed));

        assertEquals(1, countItems());
        List<OutboxMessage> credited = outboxPort.messages().stream()
                .filter(message -> "ITEM_CREDITED".equals(message.getEventType())).toList();
        assertEquals(2, credited.size());
        assertNotEquals(credited.get(0).getEventId(), credited.get(1).getEventId());
        UUID first = objectMapper.readValue(credited.get(0).getPayload(), ItemCreditedPayload.class)
                .itemInstanceId();
        UUID second = objectMapper.readValue(credited.get(1).getPayload(), ItemCreditedPayload.class)
                .itemInstanceId();
        assertEquals(first, second);
    }

    @Test
    void aRepeatedOrderOnAnInactiveAccountIsAnsweredWithItsItem() {
        // #521, INV-03: the order is looked up before the account state, like a life purchase.
        ItemConfirmed confirmed = confirmed();
        transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                "tema-09-mercado", confirmed));
        accountPort.seed(accountId, STUDENT, COHORT, false);

        assertDoesNotThrow(() -> transaction.executeWithoutResult(
                status -> confirmedHandler.handle("evt-2", "ITEM_CONFIRMED", "tema-09-mercado", confirmed)));

        assertEquals(1, countItems());
    }

    @Test
    void theUniqueIndexRejectsASecondInstanceOfTheSameOrderEvenWithoutTheServiceGuard() {
        createEquippedItem(STUDENT, "ord-same");
        InventoryItemEntity second = InventoryItemEntity.create(accountId, "test", new ItemSnapshot("cat-2",
                "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, "ord-same", 1, null, null, null, null, true));

        assertThrows(RuntimeException.class, () -> transaction.executeWithoutResult(
                status -> repository.insert(second)));

        assertEquals(1, countItems());
    }

    @Test
    void duplicateConfirmedMessageDoesNotCreateASecondInstance() {
        ItemConfirmed confirmed = confirmed();
        transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                "tema-09-mercado", confirmed));
        transaction.executeWithoutResult(status -> confirmedHandler.handle("evt-1", "ITEM_CONFIRMED",
                "tema-09-mercado", confirmed));

        assertEquals(1, countItems());
    }

    @Test
    void reserveThenResolveConsumesTheLastChargeAndEmitsItemConsumed() {
        UUID itemId = createEquippedItem(STUDENT, "ord-1");
        reserve(accountId, itemId, "chl-1");

        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, "chl-1", List.of(itemId), "evt-1",
                        "motor-test"));

        InventoryItemEntity item = repository.findById(itemId).orElseThrow();
        assertEquals(ItemStatus.CONSUMED, item.getStatus());
        assertEquals("chl-1", item.getConsumedChallengeId());
        assertTrue(outboxPort.messages().stream().anyMatch(message -> "ITEM_CONSUMED".equals(message.getEventType())));
    }

    @Test
    void aBrokenReservedItemThatMotorListsLeavesACriticalLineWithItsUsesAndStillFails() {
        UUID itemId = createEquippedItem(STUDENT, "ord-1");
        reserve(accountId, itemId, "chl-1");
        breakUses(itemId);

        List<String> messages = resolveCapturingCritical(List.of(itemId), true);

        assertEquals(1, messages.size());
        assertTrue(messages.get(0).startsWith("CRITICAL:"));
        assertTrue(messages.get(0).contains(itemId.toString()));
        assertTrue(messages.get(0).contains(accountId.toString()));
        assertTrue(messages.get(0).contains("has 0 of 1 uses left"));
        assertTrue(messages.get(0).contains("chl-1"));
        assertEquals(ItemStatus.RESERVED, repository.findById(itemId).orElseThrow().getStatus());
    }

    @Test
    void aBrokenReservedItemThatMotorDoesNotListStillLeavesTheAlarmAndGoesBackToItsRow() {
        UUID itemId = createEquippedItem(STUDENT, "ord-1");
        reserve(accountId, itemId, "chl-1");
        breakUses(itemId);

        List<String> messages = resolveCapturingCritical(List.of(), false);

        assertEquals(1, messages.size());
        assertTrue(messages.get(0).contains(itemId.toString()));
        assertEquals(ItemStatus.EQUIPPED, repository.findById(itemId).orElseThrow().getStatus());
    }

    @Test
    void everyBrokenReservedItemIsReportedEvenThoughTheSettlementFailsOnTheFirst() {
        UUID first = createEquippedItem(STUDENT, "ord-1");
        UUID second = createEquippedItemWithEffect(STUDENT, "ord-2", "BOOST_XP");
        reserve(accountId, first, "chl-1");
        reserve(accountId, second, "chl-1");
        breakUses(first);
        breakUses(second);

        List<String> messages = resolveCapturingCritical(List.of(first, second), true);

        assertEquals(2, messages.size());
        assertTrue(messages.stream().anyMatch(message -> message.contains(first.toString())));
        assertTrue(messages.stream().anyMatch(message -> message.contains(second.toString())));
    }

    @Test
    void reserveRejectsAnItemThatIsNotEquippedWithoutReservingAnyOther() {
        UUID equippedId = createEquippedItem(STUDENT, "ord-1");
        UUID availableId = transaction.execute(status ->
                createItemInstance(itemService, "evt-available", confirmed(STUDENT, "ord-2")).getId());

        assertThrows(ItemNotAvailableException.class, () -> transaction.executeWithoutResult(status ->
                itemService.reserveItemsForChallenge(accountId, "chl-1", List.of(equippedId, availableId))));

        assertEquals(ItemStatus.EQUIPPED, repository.findById(equippedId).orElseThrow().getStatus());
        assertEquals(ItemStatus.AVAILABLE, repository.findById(availableId).orElseThrow().getStatus());
    }

    @Test
    void aFailureAfterResolvingRollsBackTheItemTransitionToo() {
        UUID itemId = createEquippedItem(STUDENT, "ord-1");
        reserve(accountId, itemId, "chl-1");

        assertThrows(RuntimeException.class, () -> transaction.executeWithoutResult(status -> {
            itemService.resolveReservedItemsForChallenge(accountId, "chl-1", List.of(itemId), "evt-1", "motor-test");
            throw new IllegalStateException("simulated downstream ledger failure");
        }));

        InventoryItemEntity item = repository.findById(itemId).orElseThrow();
        assertEquals(ItemStatus.RESERVED, item.getStatus());
        assertEquals("chl-1", item.getReservedChallengeId());
    }

    @Test
    void resolveOutsideATransactionFailsExplicitly() {
        assertThrows(IllegalStateException.class,
                () -> itemService.resolveReservedItemsForChallenge(accountId, "chl-1", List.of(), "evt-1",
                        "motor-test"));
    }

    @Test
    void releaseOutsideATransactionFailsExplicitly() {
        assertThrows(IllegalStateException.class,
                () -> itemService.releaseReservedItemsForChallenge(accountId, "chl-1"));
    }

    @Test
    void releaseReturnsReservedItemToItsRowWithoutAnyEvent() {
        UUID itemId = createEquippedItem(STUDENT, "ord-1");
        reserve(accountId, itemId, "chl-1");

        List<UUID> released = transaction.execute(status ->
                itemService.releaseReservedItemsForChallenge(accountId, "chl-1"));

        assertEquals(List.of(itemId), released);
        InventoryItemEntity item = repository.findById(itemId).orElseThrow();
        assertEquals(ItemStatus.EQUIPPED, item.getStatus());
        assertNull(item.getReservedChallengeId());
        assertTrue(outboxPort.messages().stream().noneMatch(message -> "ITEM_CONSUMED".equals(message.getEventType())));
    }

    @Test
    void resolvingOneAccountDoesNotTouchAnotherAccountsItemsForTheSameChallenge() {
        UUID otherAccount = seedAccount("student-2");
        UUID myItemId = createEquippedItem(STUDENT, "ord-1");
        UUID otherItemId = createEquippedItem("student-2", "ord-2");
        reserve(accountId, myItemId, "chl-shared");
        reserve(otherAccount, otherItemId, "chl-shared");

        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, "chl-shared", List.of(myItemId), "evt-1",
                        "motor-test"));

        assertEquals(ItemStatus.CONSUMED, repository.findById(myItemId).orElseThrow().getStatus());
        assertEquals(ItemStatus.RESERVED, repository.findById(otherItemId).orElseThrow().getStatus());
    }

    @Test
    void releasingOneAccountDoesNotTouchAnotherAccountsItemsForTheSameChallenge() {
        UUID otherAccount = seedAccount("student-2");
        UUID myItemId = createEquippedItem(STUDENT, "ord-1");
        UUID otherItemId = createEquippedItem("student-2", "ord-2");
        reserve(accountId, myItemId, "chl-shared");
        reserve(otherAccount, otherItemId, "chl-shared");

        transaction.executeWithoutResult(status ->
                itemService.releaseReservedItemsForChallenge(accountId, "chl-shared"));

        assertEquals(ItemStatus.EQUIPPED, repository.findById(myItemId).orElseThrow().getStatus());
        assertEquals(ItemStatus.RESERVED, repository.findById(otherItemId).orElseThrow().getStatus());
    }

    @Test
    void deactivateReturnsEquippedAndReservedToAvailableAndMarksEveryRecordInactive() {
        UUID equipped = createEquippedItem(STUDENT, "ord-1");
        UUID reserved = createEquippedItemWithEffect(STUDENT, "ord-2", "BOOST_XP");
        reserve(accountId, reserved, "chl-1");
        UUID available = createAvailableItem("ord-3");
        UUID consumed = createConsumedItem("ord-4", "chl-2", "BOOST_COINS");

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        assertItem(equipped, ItemStatus.AVAILABLE, false);
        assertItem(reserved, ItemStatus.AVAILABLE, false);
        assertNull(repository.findById(reserved).orElseThrow().getReservedChallengeId());
        assertItem(available, ItemStatus.AVAILABLE, false);
        assertItem(consumed, ItemStatus.CONSUMED, false);
    }

    @Test
    void deactivatePreservesChargesAndTheConsumedHistory() {
        UUID twoCharges = createEquippedItem(STUDENT, "ord-1", "ITEM-PLACEHOLDER-2");
        reserve(accountId, twoCharges, "chl-1");
        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, "chl-1", List.of(twoCharges), "evt-1",
                        "motor-test"));
        UUID consumed = createConsumedItem("ord-2", "chl-2", "BOOST_XP");

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        InventoryItemEntity partlyUsed = repository.findById(twoCharges).orElseThrow();
        assertEquals(1, partlyUsed.getRemainingUses());
        assertEquals(ItemStatus.AVAILABLE, partlyUsed.getStatus());
        InventoryItemEntity spent = repository.findById(consumed).orElseThrow();
        assertEquals(0, spent.getRemainingUses());
        assertEquals("chl-2", spent.getConsumedChallengeId());
        assertNotNull(spent.getConsumedDatetime());
    }

    @Test
    void deactivateWritesNoEvent() {
        createEquippedItem(STUDENT, "ord-1");
        int eventsBefore = outboxPort.messages().size();

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        assertEquals(eventsBefore, outboxPort.messages().size());
    }

    @Test
    void deactivatingAnAlreadyDeactivatedAccountChangesNothing() {
        UUID equipped = createEquippedItem(STUDENT, "ord-1");
        UUID consumed = createConsumedItem("ord-2", "chl-1", "BOOST_XP");
        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));
        int eventsBefore = outboxPort.messages().size();

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        assertItem(equipped, ItemStatus.AVAILABLE, false);
        assertItem(consumed, ItemStatus.CONSUMED, false);
        assertEquals(eventsBefore, outboxPort.messages().size());
    }

    @Test
    void deactivateOnAnAccountWithoutItemsDoesNothing() {
        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        assertEquals(0, countItems());
    }

    @Test
    void reactivateOnlyRevertsTheInactiveMark() {
        UUID equipped = createEquippedItem(STUDENT, "ord-1");
        UUID twoCharges = createEquippedItem(STUDENT, "ord-2", "ITEM-PLACEHOLDER-2", "BOOST_XP");
        reserve(accountId, twoCharges, "chl-1");
        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, "chl-1", List.of(twoCharges), "evt-1",
                        "motor-test"));
        UUID consumed = createConsumedItem("ord-3", "chl-2", "BOOST_COINS");
        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        transaction.executeWithoutResult(status -> lifecycleService.reactivateInventoryForAccount(accountId));

        assertItem(equipped, ItemStatus.AVAILABLE, true);
        assertItem(twoCharges, ItemStatus.AVAILABLE, true);
        assertEquals(1, repository.findById(twoCharges).orElseThrow().getRemainingUses());
        assertItem(consumed, ItemStatus.CONSUMED, true);
        assertEquals(0, repository.findById(consumed).orElseThrow().getRemainingUses());
    }

    @Test
    void deactivateRollsBackTogetherWithTheCaller() {
        UUID equipped = createEquippedItem(STUDENT, "ord-1");

        assertThrows(IllegalStateException.class, () -> transaction.executeWithoutResult(status -> {
            lifecycleService.deactivateInventoryForAccount(accountId);
            throw new IllegalStateException("simulated failure in the account deactivation flow");
        }));

        assertItem(equipped, ItemStatus.EQUIPPED, true);
    }

    @Test
    void deactivatingOneAccountDoesNotTouchAnotherAccount() {
        UUID otherAccount = seedAccount("student-2");
        UUID mine = createEquippedItem(STUDENT, "ord-1");
        UUID theirs = createEquippedItem("student-2", "ord-2");

        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));

        assertItem(mine, ItemStatus.AVAILABLE, false);
        assertItem(theirs, ItemStatus.EQUIPPED, true);
        assertEquals(otherAccount, repository.findById(theirs).orElseThrow().getAccountId());
    }

    @Test
    void deactivateAndReactivateOutsideATransactionFailExplicitly() {
        assertThrows(IllegalStateException.class, () -> lifecycleService.deactivateInventoryForAccount(accountId));
        assertThrows(IllegalStateException.class, () -> lifecycleService.reactivateInventoryForAccount(accountId));
    }

    private void assertItem(UUID itemId, ItemStatus expectedStatus, boolean expectedActive) {
        InventoryItemEntity item = repository.findById(itemId).orElseThrow();
        assertEquals(expectedStatus, item.getStatus());
        assertEquals(expectedActive, item.isActive());
    }

    private UUID createAvailableItem(String orderId) {
        return transaction.execute(status ->
                createItemInstance(itemService, "evt-" + orderId, confirmed(STUDENT, orderId)).getId());
    }

    private UUID createConsumedItem(String orderId, String challengeId) {
        UUID itemId = createEquippedItem(STUDENT, orderId);
        reserve(accountId, itemId, challengeId);
        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, challengeId, List.of(itemId), "evt-1",
                        "motor-test"));
        return itemId;
    }

    private UUID createConsumedItem(String orderId, String challengeId, String effect) {
        UUID itemId = createEquippedItemWithEffect(STUDENT, orderId, effect);
        reserve(accountId, itemId, challengeId);
        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, challengeId, List.of(itemId), "evt-1",
                        "motor-test"));
        return itemId;
    }

    // ---- reservation of the items that apply to a challenge --------------------------------

    @Test
    void reserveApplicableReservesOnlyTheEquippedItemsOfTheRowOfTheContentType() {
        UUID allScope = createEquippedItem(STUDENT, "ord-1");
        UUID practical = createEquippedItemWithEffect(STUDENT, "ord-2", "BOOST_XP");
        UUID theoretical = createEquippedItemWithEffect(STUDENT, "ord-3", "BOOST_COINS");
        UUID allInTheoretical = createEquippedItemWithEffect(STUDENT, "ord-4", "EXTRA_LIFE");
        UUID withoutScope = createEquippedItemWithEffect(STUDENT, "ord-5", "OTHER_EFFECT");
        setScope(allScope, "ALL");
        setScope(practical, "PRACTICAL_ONLY");
        setScope(theoretical, "THEORETICAL_ONLY");
        setRow(theoretical, "THEORETICAL");
        setScope(allInTheoretical, "ALL");
        setRow(allInTheoretical, "THEORETICAL");
        // Each item has its own effect so all applicable rows can be reserved.

        List<ReservedItem> reserved = reserveApplicable("chl-1", "PRACTICAL");

        assertEquals(Set.of(allScope, practical, withoutScope), idsOf(reserved));
        assertEquals(ItemStatus.RESERVED, repository.findById(allScope).orElseThrow().getStatus());
        assertEquals(ItemStatus.RESERVED, repository.findById(practical).orElseThrow().getStatus());
        assertEquals(ItemStatus.RESERVED, repository.findById(withoutScope).orElseThrow().getStatus());
        assertEquals("chl-1", repository.findById(practical).orElseThrow().getReservedChallengeId());
        assertEquals(ItemStatus.EQUIPPED, repository.findById(theoretical).orElseThrow().getStatus());
        assertEquals(ItemStatus.EQUIPPED, repository.findById(allInTheoretical).orElseThrow().getStatus());
    }

    @Test
    void reserveApplicableFollowsTheContentTypeForTheItemsOfTheTheoreticalRow() {
        UUID practical = createEquippedItem(STUDENT, "ord-1");
        UUID theoretical = createEquippedItemWithEffect(STUDENT, "ord-2", "BOOST_XP");
        setScope(practical, "PRACTICAL_ONLY");
        setScope(theoretical, "THEORETICAL_ONLY");
        setRow(theoretical, "THEORETICAL");

        List<ReservedItem> reserved = reserveApplicable("chl-1", "THEORETICAL");

        assertEquals(Set.of(theoretical), idsOf(reserved));
        assertEquals(ItemStatus.EQUIPPED, repository.findById(practical).orElseThrow().getStatus());
    }

    @Test
    void reserveApplicableReturnsEmptyWhenNothingIsEquippedOrNothingApplies() {
        assertTrue(reserveApplicable("chl-1", "PRACTICAL").isEmpty());

        UUID theoretical = createEquippedItem(STUDENT, "ord-1");
        setRow(theoretical, "THEORETICAL");

        assertTrue(reserveApplicable("chl-2", "PRACTICAL").isEmpty());
        assertEquals(ItemStatus.EQUIPPED, repository.findById(theoretical).orElseThrow().getStatus());
    }

    @Test
    void reserveApplicableReservesTheItemsNotUsableInExamsOnlyWhenTheAttemptIsNotAnExam() {
        UUID noExams = createEquippedItem(STUDENT, "ord-1");
        jdbc.update("update inventory_items set usable_in_exams = false where id = ?", noExams);

        assertTrue(reserveApplicable("chl-1", "PRACTICAL", true).isEmpty());
        assertEquals(ItemStatus.EQUIPPED, repository.findById(noExams).orElseThrow().getStatus());

        assertEquals(Set.of(noExams), idsOf(reserveApplicable("chl-2", "PRACTICAL", false)));
        assertEquals(ItemStatus.RESERVED, repository.findById(noExams).orElseThrow().getStatus());
    }

    @Test
    void reserveApplicableOnARetryReturnsTheSameItemsAndReservesNothingElse() {
        UUID first = createEquippedItem(STUDENT, "ord-1");
        List<ReservedItem> original = reserveApplicable("chl-1", "PRACTICAL");
        // An item equipped after the first call: the retry must not pick it up for the same challenge.
        UUID lateItem = createEquippedItemWithEffect(STUDENT, "ord-2", "BOOST_XP");

        List<ReservedItem> retry = reserveApplicable("chl-1", "PRACTICAL");

        assertEquals(Set.of(first), idsOf(original));
        assertEquals(idsOf(original), idsOf(retry));
        assertEquals(ItemStatus.EQUIPPED, repository.findById(lateItem).orElseThrow().getStatus());
    }

    @Test
    void reserveApplicableDoesNotTouchTheItemsOfAnotherAccount() {
        seedAccount("student-2");
        UUID mine = createEquippedItem(STUDENT, "ord-1");
        UUID theirs = createEquippedItem("student-2", "ord-2");

        List<ReservedItem> reserved = reserveApplicable("chl-1", "PRACTICAL");

        assertEquals(Set.of(mine), idsOf(reserved));
        assertEquals(ItemStatus.EQUIPPED, repository.findById(theirs).orElseThrow().getStatus());
        assertEquals(1, jdbc.queryForObject("select count(*) from inventory_items where status = 'RESERVED'",
                Integer.class));
    }

    private UUID seedAccount(String studentId) {
        UUID id = UUID.randomUUID();
        accountPort.seed(id, studentId, COHORT, true);
        jdbc.update("insert into student_accounts (id) values (?)", id);
        return id;
    }

    // A reserved item with no uses left cannot happen by the rules: only a bug or a manual edit does.
    private void breakUses(UUID itemId) {
        jdbc.update("update inventory_items set remaining_uses = 0 where id = ?", itemId);
    }

    private List<String> resolveCapturingCritical(List<UUID> listed, boolean expectFailure) {
        try (LogCapture captured = LogCapture.start(InventoryItemServiceImpl.class, Level.ERROR)) {
            Runnable resolve = () -> transaction.executeWithoutResult(status ->
                    itemService.resolveReservedItemsForChallenge(accountId, "chl-1", listed, "evt-1", "motor-test"));
            if (expectFailure) {
                assertThrows(IllegalStateException.class, resolve::run);
            } else {
                resolve.run();
            }
            return captured.messages();
        }
    }

    private UUID createEquippedItem(String studentId, String orderId) {
        return createEquippedItem(studentId, orderId, SINGLE_CHARGE_ITEM);
    }

    private UUID createEquippedItem(String studentId, String orderId, String catalogItemId) {
        return createEquippedItem(studentId, orderId, catalogItemId, "ABSORB_FAILURE");
    }

    private UUID createEquippedItemWithEffect(String studentId, String orderId, String effect) {
        return createEquippedItem(studentId, orderId, SINGLE_CHARGE_ITEM, effect);
    }

    private UUID createEquippedItem(String studentId, String orderId, String catalogItemId, String effect) {
        UUID itemId = transaction.execute(status -> createItemInstance(itemService, "evt-" + orderId,
                confirmed(studentId, orderId, catalogItemId, effect)).getId());
        transaction.executeWithoutResult(status -> transactionService.equipItems("evt-eq-" + orderId,
                new ItemEquipRequested(studentId, COHORT, List.of(itemId), EquipmentRow.PRACTICAL)));
        return itemId;
    }

    private void reserve(UUID owningAccountId, UUID itemId, String challengeId) {
        List<ReservedItem> reserved = transaction.execute(status ->
                itemService.reserveItemsForChallenge(owningAccountId, challengeId, List.of(itemId)));
        assertEquals(1, reserved.size());
    }

    private List<ReservedItem> reserveApplicable(String challengeId, String contentType) {
        return reserveApplicable(challengeId, contentType, true);
    }

    private List<ReservedItem> reserveApplicable(String challengeId, String contentType, boolean isExam) {
        return transaction.execute(status ->
                itemService.reserveApplicableItemsForChallenge(accountId, challengeId, contentType,
                        ItemSelectionFilter.none(), isExam));
    }

    // Moves an equipped item to another row, as the PUT of the student would.
    private void setRow(UUID itemId, String row) {
        jdbc.update("update inventory_items set equipped_row = ? where id = ?", row, itemId);
    }

    private void setScope(UUID itemId, String scope) {
        jdbc.update("update inventory_items set applicable_challenge_scope = ? where id = ?", scope,
                itemId);
    }

    private static Set<UUID> idsOf(List<ReservedItem> reserved) {
        return reserved.stream().map(ReservedItem::itemInstanceId).collect(Collectors.toSet());
    }

    private int countItems() {
        return jdbc.queryForObject("select count(*) from inventory_items", Integer.class);
    }

    private static ItemConfirmed confirmed() {
        return confirmed(STUDENT, "ord-1");
    }

    private static ItemConfirmed confirmed(String studentId, String orderId) {
        return confirmed(studentId, orderId, SINGLE_CHARGE_ITEM);
    }

    private static ItemConfirmed confirmed(String studentId, String orderId, String catalogItemId) {
        return confirmed(studentId, orderId, catalogItemId, "ABSORB_FAILURE");
    }

    private static ItemConfirmed confirmed(String studentId, String orderId, String catalogItemId, String effect) {
        int charges = "ITEM-PLACEHOLDER-2".equals(catalogItemId) ? 2 : 1;
        return new ItemConfirmed(studentId, COHORT, orderId, catalogItemId, "Shield", "SHIELD",
                effect, charges, "ALL", null, null, null, InventoryItemFixtures.factorNodeFor(effect), null, BooleanNode.TRUE);
    }
}
