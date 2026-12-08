package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemEquipRequested;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import com.fasterxml.jackson.databind.node.BooleanNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.InventoryPersistenceConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryAccountPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryIdempotencyPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryIdentityPort;
import testconfig.InventoryWriteIntegrationConfiguration.TestInventoryOutboxPort;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

import static ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures.createItemInstance;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 + in-memory ports: the queries end to end, from the account down to the item rows. */
@SpringJUnitConfig(classes = {InventoryPersistenceConfiguration.class, InventoryWriteIntegrationConfiguration.class})
class InventoryQueryServiceIntegrationTest {

    private static final String STUDENT = "student-1";
    private static final String OTHER_STUDENT = "student-2";
    private static final String COURSE = "course-1";
    private static final String OTHER_COURSE = "course-2";
    private static final String SINGLE_CHARGE_ITEM = "ITEM-PLACEHOLDER-1";

    private final InventoryQueryService queryService;
    private final InventoryItemService itemService;
    private final InventoryAccountLifecycleService lifecycleService;
    private final InventoryItemTransactionService transactionService;
    private final TestInventoryAccountPort accountPort;
    private final TestInventoryIdentityPort identityPort;
    private final TestInventoryOutboxPort outboxPort;
    private final TestInventoryIdempotencyPort idempotencyPort;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    private UUID accountId;

    @Autowired
    InventoryQueryServiceIntegrationTest(InventoryQueryService queryService, InventoryItemService itemService,
                                         InventoryAccountLifecycleService lifecycleService,
                                         InventoryItemTransactionService transactionService,
                                         TestInventoryAccountPort accountPort,
                                         TestInventoryIdentityPort identityPort,
                                         TestInventoryOutboxPort outboxPort,
                                         TestInventoryIdempotencyPort idempotencyPort,
                                         PlatformTransactionManager manager, DataSource dataSource) {
        this.queryService = queryService;
        this.itemService = itemService;
        this.lifecycleService = lifecycleService;
        this.transactionService = transactionService;
        this.accountPort = accountPort;
        this.identityPort = identityPort;
        this.outboxPort = outboxPort;
        this.idempotencyPort = idempotencyPort;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void cleanUpAndSeedAccount() {
        jdbc.update("delete from inventory_items");
        jdbc.update("delete from student_accounts");
        outboxPort.reset();
        idempotencyPort.clear();
        identityPort.anonymous();
        accountId = seedAccount(STUDENT, COURSE, true, 2, 1, new BigDecimal("1000.00"), new BigDecimal("150.00"));
    }

    @Test
    void aStudentSeesTheirOwnItemsInEveryState() {
        UUID available = createAvailable("ord-1");
        UUID equipped = createEquipped("ord-2");
        UUID reserved = createEquipped("ord-3", "BOOST_XP");
        reserve(reserved, "chl-1");
        UUID consumed = createConsumed("ord-4", "chl-2", "BOOST_COINS");
        identityPort.actAs(STUDENT, InventoryRole.ALUMNO);

        List<InventoryItemResponse> items = queryService.getMyInventory(COURSE).items();

        assertEquals(4, items.size());
        assertEquals(ItemStatus.AVAILABLE, statusOf(items, available));
        assertEquals(ItemStatus.EQUIPPED, statusOf(items, equipped));
        assertEquals(ItemStatus.RESERVED, statusOf(items, reserved));
        assertEquals(ItemStatus.CONSUMED, statusOf(items, consumed));
        assertNotNull(items.get(0).createdDatetime());
        // A single-charge shield: born with 1 charge, it has 1 left until it is spent, then 0.
        assertEquals(1, chargesOf(items, available).maxCharges());
        assertEquals(1, chargesOf(items, available).remainingUses());
        assertEquals(1, chargesOf(items, consumed).maxCharges());
        assertEquals(0, chargesOf(items, consumed).remainingUses());
    }

    @Test
    void aStudentWithoutItemsSeesAnEmptyListAndNotAnError() {
        identityPort.actAs(STUDENT, InventoryRole.ALUMNO);

        assertTrue(queryService.getMyInventory(COURSE).items().isEmpty());
    }

    @Test
    void theSameStudentInAnotherCourseIsNeverMixedIn() {
        UUID inThisCourse = createAvailable("ord-1");
        seedAccount(STUDENT, OTHER_COURSE, true, 5, 0);
        UUID inOtherCourse = transaction.execute(status -> createItemInstance(itemService, "evt-other",
                confirmed(STUDENT, OTHER_COURSE, "ord-other")).getId());
        identityPort.actAs(STUDENT, InventoryRole.ALUMNO);

        List<UUID> thisCourse = queryService.getMyInventory(COURSE).items().stream()
                .map(InventoryItemResponse::itemInstanceId).toList();
        List<UUID> otherCourse = queryService.getMyInventory(OTHER_COURSE).items().stream()
                .map(InventoryItemResponse::itemInstanceId).toList();

        assertEquals(List.of(inThisCourse), thisCourse);
        assertEquals(List.of(inOtherCourse), otherCourse);
    }

    @Test
    void anAdministratorSeesTheHistoryOfAnActiveAccountInEveryState() {
        createAvailable("ord-1");
        createEquipped("ord-2");
        UUID reserved = createEquipped("ord-3", "BOOST_XP");
        reserve(reserved, "chl-1");
        UUID consumed = createConsumed("ord-4", "chl-2", "BOOST_COINS");
        identityPort.actAs("admin-1", InventoryRole.ADMIN);

        ItemHistoryPageResponse page = queryService.getItemHistory(STUDENT, COURSE, 0, 20);

        assertEquals(4, page.totalElements());
        assertEquals(1, page.totalPages());
        ItemHistoryEntryResponse spent = page.content().stream()
                .filter(entry -> entry.itemInstanceId().equals(consumed)).findFirst().orElseThrow();
        assertEquals(ItemStatus.CONSUMED, spent.status());
        assertEquals("ord-4", spent.orderId());
        assertEquals("chl-2", spent.consumedChallengeId());
        assertNotNull(spent.consumedDatetime());
    }

    @Test
    void theHistoryOfADeactivatedAccountStillShowsEverythingIncludingWhatWasConsumed() {
        createEquipped("ord-1");
        UUID consumed = createConsumed("ord-2", "chl-1", "BOOST_XP");
        transaction.executeWithoutResult(status -> lifecycleService.deactivateInventoryForAccount(accountId));
        identityPort.actAs("admin-1", InventoryRole.ADMIN);

        ItemHistoryPageResponse page = queryService.getItemHistory(STUDENT, COURSE, 0, 20);

        assertEquals(2, page.totalElements());
        ItemHistoryEntryResponse spent = page.content().stream()
                .filter(entry -> entry.itemInstanceId().equals(consumed)).findFirst().orElseThrow();
        assertEquals(ItemStatus.CONSUMED, spent.status());
        assertEquals("chl-1", spent.consumedChallengeId());
    }

    @Test
    void theHistoryPagesFollowOneAnotherWithoutGapsOrRepeats() {
        UUID oldest = createAvailableCreatedAt("ord-1", "2026-09-01T10:00:00Z");
        UUID middle = createAvailableCreatedAt("ord-2", "2026-09-02T10:00:00Z");
        UUID newest = createAvailableCreatedAt("ord-3", "2026-09-03T10:00:00Z");
        identityPort.actAs("admin-1", InventoryRole.ADMIN);

        ItemHistoryPageResponse first = queryService.getItemHistory(STUDENT, COURSE, 0, 2);
        ItemHistoryPageResponse second = queryService.getItemHistory(STUDENT, COURSE, 1, 2);

        assertEquals(List.of(newest, middle), idsOf(first));
        assertEquals(List.of(oldest), idsOf(second));
        assertEquals(3, first.totalElements());
        assertEquals(3, second.totalElements());
        assertEquals(2, first.totalPages());
        assertEquals(2, second.totalPages());
    }

    @Test
    void aPageBeyondTheEndIsEmptyButStillReportsTheTotals() {
        createAvailable("ord-1");
        createAvailable("ord-2");
        identityPort.actAs("admin-1", InventoryRole.ADMIN);

        ItemHistoryPageResponse beyond = queryService.getItemHistory(STUDENT, COURSE, 5, 2);

        assertTrue(beyond.content().isEmpty());
        assertEquals(2, beyond.totalElements());
        assertEquals(1, beyond.totalPages());
    }

    @Test
    void equipSummaryCombinesTheLivesOfTheAccountWithItsItems() {
        UUID equipped = createEquipped("ord-1");
        UUID idle = createAvailable("ord-2");
        identityPort.actAs("roadmap", InventoryRole.MS);

        EquipSummaryResponse summary = queryService.getEquipSummary(STUDENT, COURSE);

        assertEquals(2, summary.currentLives());
        assertEquals(1, summary.reservedLives());
        assertEquals(new BigDecimal("850.00"), summary.availableBalance());
        assertEquals(2, summary.items().size());
        assertTrue(summary.items().stream().allMatch(item -> "ITEM-PLACEHOLDER-1".equals(item.catalogItemId())
                && "ABSORB_FAILURE".equals(item.itemEffect()) && item.applicableChallengeScope() == ApplicableChallengeScope.ALL
                && item.maxCharges() == 1 && item.remainingUses() == 1));
        assertTrue(summary.items().stream().anyMatch(item -> item.itemInstanceId().equals(equipped)
                && item.status() == ItemStatus.EQUIPPED));
        assertTrue(summary.items().stream().anyMatch(item -> item.itemInstanceId().equals(idle)
                && item.status() == ItemStatus.AVAILABLE));
    }

    @Test
    void equipSummaryOfAStudentAskingForAnotherStudentIsDenied() {
        seedAccount(OTHER_STUDENT, COURSE, true, 3, 0);
        identityPort.actAs(STUDENT, InventoryRole.ALUMNO);

        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getEquipSummary(OTHER_STUDENT, COURSE));
        assertEquals(2, queryService.getEquipSummary(STUDENT, COURSE).currentLives());
    }

    @Test
    void aTeacherIsDeniedTheEquipSummaryOfAStudent() {
        // The staff role of the routes by studentId is checked at the controller
        // now; what the service still decides is the summary of another person.
        identityPort.actAs("teacher-1", InventoryRole.PROFESOR);

        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getEquipSummary(STUDENT, COURSE));
    }

    @Test
    void aCallerWithoutIdentityIsDeniedEverywhere() {
        identityPort.anonymous();

        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getInventory(STUDENT, COURSE));
        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getItemHistory(STUDENT, COURSE, 0, 20));
        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getEquipSummary(STUDENT, COURSE));
        assertThrows(InventoryAccessDeniedException.class, () -> queryService.getMyInventory(COURSE));
    }

    @Test
    void queriesWriteNothingAndPublishNothing() {
        createEquipped("ord-1");
        int eventsBefore = outboxPort.messages().size();
        Integer rowsBefore = jdbc.queryForObject("select count(*) from inventory_items", Integer.class);
        identityPort.actAs("admin-1", InventoryRole.ADMIN);

        queryService.getInventory(STUDENT, COURSE);
        queryService.getItemHistory(STUDENT, COURSE, 0, 20);
        queryService.getEquipSummary(STUDENT, COURSE);

        assertEquals(eventsBefore, outboxPort.messages().size());
        assertEquals(rowsBefore, jdbc.queryForObject("select count(*) from inventory_items", Integer.class));
    }

    private UUID seedAccount(String studentId, String courseId, boolean active, int currentLives, int reservedLives) {
        return seedAccount(studentId, courseId, active, currentLives, reservedLives, BigDecimal.ZERO,
                BigDecimal.ZERO);
    }

    private UUID seedAccount(String studentId, String courseId, boolean active, int currentLives, int reservedLives,
                             BigDecimal totalBalance, BigDecimal reservedBalance) {
        UUID id = UUID.randomUUID();
        accountPort.seed(id, studentId, courseId, active, currentLives, reservedLives, totalBalance,
                reservedBalance);
        jdbc.update("insert into student_accounts (id) values (?)", id);
        return id;
    }

    private UUID createAvailable(String orderId) {
        return createAvailable(orderId, "ABSORB_FAILURE");
    }

    private UUID createAvailable(String orderId, String effect) {
        return transaction.execute(status ->
                createItemInstance(itemService, "evt-" + orderId, confirmed(STUDENT, COURSE, orderId, effect)).getId());
    }

    private UUID createAvailableCreatedAt(String orderId, String createdAt) {
        UUID itemId = createAvailable(orderId);
        jdbc.update("update inventory_items set created_datetime = ? where id = ?",
                OffsetDateTime.parse(createdAt), itemId);
        return itemId;
    }

    private static List<UUID> idsOf(ItemHistoryPageResponse page) {
        return page.content().stream().map(ItemHistoryEntryResponse::itemInstanceId).toList();
    }

    private UUID createEquipped(String orderId) {
        return createEquipped(orderId, "ABSORB_FAILURE");
    }

    private UUID createEquipped(String orderId, String effect) {
        UUID itemId = createAvailable(orderId, effect);
        transaction.executeWithoutResult(status -> transactionService.equipItems("evt-eq-" + orderId,
                new ItemEquipRequested(STUDENT, COURSE, List.of(itemId), EquipmentRow.PRACTICAL)));
        return itemId;
    }

    private void reserve(UUID itemId, String challengeId) {
        transaction.executeWithoutResult(status ->
                itemService.reserveItemsForChallenge(accountId, challengeId, List.of(itemId)));
    }

    private UUID createConsumed(String orderId, String challengeId, String effect) {
        UUID itemId = createEquipped(orderId, effect);
        reserve(itemId, challengeId);
        transaction.executeWithoutResult(status ->
                itemService.resolveReservedItemsForChallenge(accountId, challengeId, List.of(itemId), "evt-1",
                        "motor-test"));
        return itemId;
    }

    private static InventoryItemResponse chargesOf(List<InventoryItemResponse> items, UUID itemId) {
        return items.stream().filter(item -> item.itemInstanceId().equals(itemId)).findFirst().orElseThrow();
    }

    private static ItemStatus statusOf(List<InventoryItemResponse> items, UUID itemId) {
        return items.stream().filter(item -> item.itemInstanceId().equals(itemId)).findFirst().orElseThrow().status();
    }

    private static ItemConfirmed confirmed(String studentId, String courseId, String orderId) {
        return confirmed(studentId, courseId, orderId, "ABSORB_FAILURE");
    }

    private static ItemConfirmed confirmed(String studentId, String courseId, String orderId, String effect) {
        return new ItemConfirmed(studentId, courseId, orderId, SINGLE_CHARGE_ITEM, "Escudo", "SHIELD",
                effect, 1, "ALL", null, null, null, InventoryItemFixtures.factorNodeFor(effect), null, BooleanNode.TRUE);
    }
}
