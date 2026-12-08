package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryHistoryPage;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemHistoryView;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemView;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.InventoryPersistenceConfiguration;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.time.Instant;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 tests for the inventory DDL, queries, foreign keys, check constraints and finders. */
@SpringJUnitConfig(InventoryPersistenceConfiguration.class)
class InventoryItemPersistenceTest {
    private final InventoryItemRepository repository;
    private final PlatformTransactionManager manager;
    private final DataSource dataSource;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;

    @Autowired
    InventoryItemPersistenceTest(InventoryItemRepository repository, PlatformTransactionManager manager,
                                 DataSource dataSource) {
        this.repository = repository;
        this.manager = manager;
        this.dataSource = dataSource;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Test
    void roundTripPreservesValuesAndDefaults() {
        UUID owner = account();
        InventoryItemEntity item = available(owner, 3, ApplicableChallengeScope.ALL);
        insert(item);
        InventoryItemEntity reloaded = repository.findById(item.getId()).orElseThrow();
        assertEquals(ItemStatus.AVAILABLE, reloaded.getStatus());
        assertEquals(3, reloaded.getMaxCharges());
        assertEquals(3, reloaded.getRemainingUses());
        assertEquals(ApplicableChallengeScope.ALL, reloaded.getApplicableChallengeScope());
        assertEquals("Shield", reloaded.getItemName());
        assertEquals("SHIELD", reloaded.getItemType());
        assertEquals("ABSORB_FAILURE", reloaded.getItemEffect());
        assertTrue(reloaded.isActive());
        assertNotNull(reloaded.getCreatedDatetime());
        assertNotNull(reloaded.getLastUpdatedDatetime());
        assertEquals("system", reloaded.getCreatedUser());
    }

    @Test
    void foreignKeyRejectsItemWithoutAnExistingAccount() {
        UUID missing = UUID.fromString("00000000-0000-0000-0000-00000000abcd");
        assertThrows(DataIntegrityViolationException.class, () -> insert(available(missing, 2, ApplicableChallengeScope.ALL)));
    }

    @Test
    void checkRejectsNegativeRemainingUses() {
        UUID id = insert(available(account(), 2, ApplicableChallengeScope.ALL));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update inventory_items set remaining_uses = -1 where id = ?", id));
    }

    @Test
    void checkRejectsRemainingUsesAboveMaxCharges() {
        UUID id = insert(available(account(), 2, ApplicableChallengeScope.ALL));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update inventory_items set remaining_uses = 99 where id = ?", id));
    }

    @Test
    void checkRejectsReservedWithoutChallenge() {
        UUID id = insert(available(account(), 2, ApplicableChallengeScope.ALL));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update inventory_items set status = 'RESERVED' where id = ?", id));
    }

    @Test
    void checkRejectsConsumedWithRemainingCharges() {
        UUID id = insert(available(account(), 2, ApplicableChallengeScope.ALL));
        assertThrows(DataIntegrityViolationException.class, () -> jdbc.update(
                "update inventory_items set status = 'CONSUMED', consumed_challenge_id = 'chl-1' where id = ?", id));
    }

    @Test
    void findByAccountIdReturnsOnlyThatAccount() {
        UUID owner = account();
        UUID other = account();
        insert(available(owner, 1, ApplicableChallengeScope.ALL));
        insert(available(owner, 1, ApplicableChallengeScope.ALL));
        insert(available(other, 1, ApplicableChallengeScope.ALL));
        assertEquals(2, repository.findByAccountId(owner).size());
        assertEquals(1, repository.findByAccountId(other).size());
    }

    @Test
    void findReservedReturnsOnlyReservedForThatChallenge() {
        UUID owner = account();
        UUID reservedId = insert(available(owner, 2, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> {
            InventoryItemEntity managed = repository.findById(reservedId).orElseThrow();
            managed.equip(EquipmentRow.PRACTICAL);
            managed.reserve("chl-1");
        });
        UUID otherId = insert(available(owner, 2, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> {
            InventoryItemEntity managed = repository.findById(otherId).orElseThrow();
            managed.equip(EquipmentRow.PRACTICAL);
            managed.reserve("chl-2");
        });
        List<InventoryItemEntity> result =
                repository.findByAccountIdAndReservedChallengeIdAndStatus(owner, "chl-1", ItemStatus.RESERVED);
        assertEquals(1, result.size());
        assertEquals("chl-1", result.get(0).getReservedChallengeId());
    }

    @Test
    void findByAccountIdAndStatusInReturnsOnlyMatchingStates() {
        UUID owner = account();
        insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID equippedId = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> repository.findById(equippedId).orElseThrow().equip(EquipmentRow.PRACTICAL));
        List<InventoryItemEntity> result =
                repository.findByAccountIdAndStatusIn(owner, List.of(ItemStatus.EQUIPPED));
        assertEquals(1, result.size());
        assertEquals(ItemStatus.EQUIPPED, result.get(0).getStatus());
    }

    @Test
    void findViewsReturnsProjectionInAnyState() {
        UUID owner = account();
        InventoryItemEntity item = available(owner, 1, ApplicableChallengeScope.ALL);
        insert(item);
        List<InventoryItemView> views = repository.findViewsByAccountId(owner);
        assertEquals(1, views.size());
        InventoryItemView view = views.get(0);
        assertEquals(item.getId(), view.itemInstanceId());
        assertEquals("Shield", view.itemName());
        assertEquals(ItemStatus.AVAILABLE, view.status());
        assertNotNull(view.createdDatetime());
        assertEquals("cat-item-1", view.catalogItemId());
        assertEquals("ABSORB_FAILURE", view.itemEffect());
        assertEquals(ApplicableChallengeScope.ALL, view.applicableChallengeScope());
        assertEquals(1, view.maxCharges());
        assertEquals(1, view.remainingUses());
        assertNull(view.durationMinutes());
        assertNull(view.expiresAt());
    }

    @Test
    void findViewsReturnsDurationMinutesAndNullExpiryUntilActivated() {
        UUID owner = account();
        InventoryItemEntity item = InventoryItemEntity.createTimeBased(owner, "system",
                new ItemSnapshot("cat-boost", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL,
                        "ord-boost", null, null, null, null, new BigDecimal("1.50"), true), 45);
        insert(item);

        List<InventoryItemView> views = repository.findViewsByAccountId(owner);
        assertEquals(1, views.size());
        InventoryItemView view = views.get(0);
        assertNull(view.maxCharges());
        assertNull(view.remainingUses());
        assertEquals(45, view.durationMinutes());
        assertNull(view.expiresAt(), "expiresAt is NULL before equip");

        // Equip: activates countdown
        Instant now = Instant.parse("2026-11-22T20:00:00Z");
        transaction.executeWithoutResult(status -> repository.findById(item.getId()).orElseThrow().equip(EquipmentRow.PRACTICAL, now));

        InventoryItemView viewAfterEquip = repository.findViewsByAccountId(owner).get(0);
        assertEquals(ItemStatus.EQUIPPED, viewAfterEquip.status());
        assertEquals(now.plus(java.time.Duration.ofMinutes(45)), viewAfterEquip.expiresAt());
        assertEquals(45, viewAfterEquip.durationMinutes());
    }

    @Test
    void findExpiredIdsSkipsUnactivatedAndFutureItems() {
        UUID owner = account();
        Instant now = Instant.parse("2026-11-22T20:00:00Z");

        // 1. Unactivated time-based item (expiresAt is null)
        InventoryItemEntity unactivated = InventoryItemEntity.createTimeBased(owner, "system",
                new ItemSnapshot("cat-boost-1", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL,
                        "ord-unactivated", null, null, null, null, new BigDecimal("1.50"), true), 60);
        insert(unactivated);

        // 2. Activated past-due time-based item (expiresAt <= now)
        InventoryItemEntity pastDue = InventoryItemEntity.createTimeBased(owner, "system",
                new ItemSnapshot("cat-boost-2", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL,
                        "ord-past", null, null, null, null, new BigDecimal("1.50"), true), 60);
        insert(pastDue);
        transaction.executeWithoutResult(status -> repository.findById(pastDue.getId()).orElseThrow()
                .equip(EquipmentRow.PRACTICAL, now.minus(java.time.Duration.ofMinutes(90))));

        // 3. Activated future time-based item (expiresAt > now)
        InventoryItemEntity future = InventoryItemEntity.createTimeBased(owner, "system",
                new ItemSnapshot("cat-boost-3", "Boost", "BOOST_XP", "BOOST_XP", ApplicableChallengeScope.ALL,
                        "ord-future", null, null, null, null, new BigDecimal("1.50"), true), 60);
        insert(future);
        transaction.executeWithoutResult(status -> repository.findById(future.getId()).orElseThrow()
                .equip(EquipmentRow.THEORETICAL, now));

        // 4. Charge item (not time based)
        InventoryItemEntity charges = available(owner, 2, ApplicableChallengeScope.ALL);
        insert(charges);

        List<UUID> expired = repository.findExpiredIds(now, 10);
        assertEquals(List.of(pastDue.getId()), expired,
                "findExpiredIds must ONLY return activated past-due items and skip null expiry");
    }

    @Test
    void aRevokedItemIsHiddenFromTheViewsButShownInTheHistory() {
        UUID owner = account();
        UUID kept = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID revoked = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> repository.findById(revoked).orElseThrow().revoke());

        List<InventoryItemView> views = repository.findViewsByAccountId(owner);
        InventoryHistoryPage history = repository.findHistoryByAccountId(owner, 0, 10);

        assertEquals(List.of(kept), views.stream().map(InventoryItemView::itemInstanceId).toList());
        assertEquals(2, history.totalElements());
        assertTrue(history.content().stream().anyMatch(entry -> entry.status() == ItemStatus.REVOKED));
    }

    @Test
    void findViewsByStatusListsOnlyThoseStatesAndNeverARevokedItem() {
        UUID owner = account();
        UUID other = account();
        UUID kept = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID equipped = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID revoked = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        insert(available(other, 1, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> {
            repository.findById(equipped).orElseThrow().equip(EquipmentRow.ALL_CHALLENGES);
            repository.findById(revoked).orElseThrow().revoke();
        });

        List<UUID> available = repository.findViewsByAccountId(owner, Set.of(ItemStatus.AVAILABLE)).stream()
                .map(InventoryItemView::itemInstanceId).toList();
        List<ItemStatus> asked = repository.findViewsByAccountId(owner,
                        Set.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED, ItemStatus.REVOKED)).stream()
                .map(InventoryItemView::status).toList();

        assertEquals(List.of(kept), available);
        assertEquals(2, asked.size());
        assertTrue(asked.containsAll(List.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED)));
    }

    @Test
    void findViewsCarriesTheScopeAndTheChargesThatAreLeft() {
        UUID owner = account();
        UUID id = insert(available(owner, 3, ApplicableChallengeScope.PRACTICAL_ONLY));
        transaction.executeWithoutResult(status -> {
            InventoryItemEntity item = repository.findById(id).orElseThrow();
            item.equip(EquipmentRow.PRACTICAL);
            item.reserve("chl-1");
            item.resolve("chl-1", true, Instant.now());
        });

        InventoryItemView view = repository.findViewsByAccountId(owner).get(0);

        assertEquals(ItemStatus.EQUIPPED, view.status());
        assertEquals(ApplicableChallengeScope.PRACTICAL_ONLY, view.applicableChallengeScope());
        assertEquals(3, view.maxCharges());
        assertEquals(2, view.remainingUses());
    }

    @Test
    void insertRequiresAnActiveWritableTransaction() {
        assertThrows(IllegalStateException.class, () -> repository.insert(available(account(), 1, ApplicableChallengeScope.ALL)));
    }

    @Test
    void lockByIdRequiresAnActiveTransaction() {
        assertThrows(IllegalStateException.class, () -> repository.lockById(UUID.randomUUID()));
    }

    @Test
    void lockByIdReturnsTheInstanceInsideATransaction() {
        UUID owner = account();
        UUID id = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> {
            assertTrue(repository.lockById(id).isPresent());
        });
    }

    @Test
    void transitionPersistsThroughDirtyChecking() {
        UUID owner = account();
        InventoryItemEntity item = available(owner, 2, ApplicableChallengeScope.ALL);
        insert(item);
        UUID id = item.getId();
        transaction.executeWithoutResult(status -> repository.findById(id).orElseThrow().equip(EquipmentRow.PRACTICAL));
        assertEquals(ItemStatus.EQUIPPED, repository.findById(id).orElseThrow().getStatus());
    }

    @Test
    void repositoryInterfaceExposesNoMutableOperation() {
        for (Method method : InventoryItemRepository.class.getDeclaredMethods()) {
            String name = method.getName();
            assertFalse(name.startsWith("delete") || name.startsWith("update")
                    || name.startsWith("remove") || name.startsWith("save")
                    || name.startsWith("set"), "Mutable operation exposed: " + name);
        }
    }

    @Test
    void findViewsOrdersNewestFirstAndBreaksTiesById() {
        UUID owner = account();
        UUID oldest = insertCreatedAt(owner, "ord-1", "2026-09-01T10:00:00Z");
        UUID tiedA = insertCreatedAt(owner, "ord-2", "2026-09-02T10:00:00Z");
        UUID tiedB = insertCreatedAt(owner, "ord-3", "2026-09-02T10:00:00Z");
        UUID newest = insertCreatedAt(owner, "ord-4", "2026-09-03T10:00:00Z");

        List<UUID> ids = repository.findViewsByAccountId(owner).stream()
                .map(InventoryItemView::itemInstanceId).toList();

        // The id column is CHAR(36): it sorts as text, not as java.util.UUID (signed) does.
        List<UUID> tied = List.of(tiedA, tiedB).stream()
                .sorted(Comparator.comparing(UUID::toString).reversed()).toList();
        assertEquals(List.of(newest, tied.get(0), tied.get(1), oldest), ids);
    }

    @Test
    void historyIsPagedNewestFirstAndReportsTheTotal() {
        UUID owner = account();
        UUID first = insertCreatedAt(owner, "ord-1", "2026-09-01T10:00:00Z");
        UUID second = insertCreatedAt(owner, "ord-2", "2026-09-02T10:00:00Z");
        UUID third = insertCreatedAt(owner, "ord-3", "2026-09-03T10:00:00Z");
        UUID fourth = insertCreatedAt(owner, "ord-4", "2026-09-04T10:00:00Z");
        UUID fifth = insertCreatedAt(owner, "ord-5", "2026-09-05T10:00:00Z");

        InventoryHistoryPage page0 = repository.findHistoryByAccountId(owner, 0, 2);
        InventoryHistoryPage page1 = repository.findHistoryByAccountId(owner, 1, 2);
        InventoryHistoryPage page2 = repository.findHistoryByAccountId(owner, 2, 2);
        InventoryHistoryPage page3 = repository.findHistoryByAccountId(owner, 3, 2);

        assertEquals(List.of(fifth, fourth), idsOf(page0));
        assertEquals(List.of(third, second), idsOf(page1));
        assertEquals(List.of(first), idsOf(page2));
        assertTrue(page3.content().isEmpty());
        assertEquals(5, page0.totalElements());
        assertEquals(5, page3.totalElements());
    }

    @Test
    void historyIncludesEveryStateAndInactiveRecordsWithTheConsumptionFields() {
        UUID owner = account();
        UUID consumed = insertCreatedAt(owner, "ord-consumed", "2026-09-01T10:00:00Z");
        UUID equipped = insertCreatedAt(owner, "ord-equipped", "2026-09-02T10:00:00Z");
        UUID idle = insertCreatedAt(owner, "ord-idle", "2026-09-03T10:00:00Z");
        transaction.executeWithoutResult(status -> {
            InventoryItemEntity item = repository.findById(consumed).orElseThrow();
            item.equip(EquipmentRow.PRACTICAL);
            item.reserve("chl-450");
            item.resolve("chl-450", true, Instant.now());
            repository.findById(equipped).orElseThrow().equip(EquipmentRow.PRACTICAL);
        });
        jdbc.update("update inventory_items set is_active = false where account_id = ?", owner);

        List<InventoryItemHistoryView> rows = repository.findHistoryByAccountId(owner, 0, 10).content();

        assertEquals(List.of(idle, equipped, consumed), rows.stream().map(InventoryItemHistoryView::itemInstanceId)
                .toList());
        assertEquals(ItemStatus.AVAILABLE, rows.get(0).status());
        assertEquals(ItemStatus.EQUIPPED, rows.get(1).status());
        InventoryItemHistoryView spent = rows.get(2);
        assertEquals(ItemStatus.CONSUMED, spent.status());
        assertEquals("ord-consumed", spent.orderId());
        assertEquals("chl-450", spent.consumedChallengeId());
        assertNotNull(spent.consumedDatetime());
        assertNull(rows.get(0).consumedChallengeId());
        assertNull(rows.get(0).consumedDatetime());
    }

    @Test
    void historyOnlyReturnsTheRequestedAccount() {
        UUID mine = account();
        UUID other = account();
        UUID mineId = insertCreatedAt(mine, "ord-1", "2026-09-01T10:00:00Z");
        insertCreatedAt(other, "ord-2", "2026-09-02T10:00:00Z");

        InventoryHistoryPage page = repository.findHistoryByAccountId(mine, 0, 10);

        assertEquals(List.of(mineId), idsOf(page));
        assertEquals(1, page.totalElements());
    }

    @Test
    void historyOfAnAccountWithoutItemsIsAnEmptyPage() {
        InventoryHistoryPage page = repository.findHistoryByAccountId(account(), 0, 20);

        assertTrue(page.content().isEmpty());
        assertEquals(0, page.totalElements());
    }

    @Test
    void anEnormousPageNumberIsAnEmptyPageAndDoesNotOverflow() {
        UUID owner = account();
        insertCreatedAt(owner, "ord-1", "2026-09-01T10:00:00Z");

        InventoryHistoryPage page = repository.findHistoryByAccountId(owner, Integer.MAX_VALUE, 100);

        assertTrue(page.content().isEmpty());
        assertEquals(1, page.totalElements());
    }

    @Test
    void historyRejectsANegativePageOrAnEmptySize() {
        UUID owner = account();
        assertThrows(IllegalArgumentException.class, () -> repository.findHistoryByAccountId(owner, -1, 20));
        assertThrows(IllegalArgumentException.class, () -> repository.findHistoryByAccountId(owner, 0, 0));
    }

    @Test
    void lockByAccountIdReturnsTheCurrentRowsNotACopyAlreadyInThePersistenceContext() {
        UUID owner = account();
        UUID id = insert(available(owner, 2, ApplicableChallengeScope.ALL));

        transaction.executeWithoutResult(status -> {
            InventoryItemEntity alreadyLoaded = repository.findById(id).orElseThrow();
            assertEquals(ItemStatus.AVAILABLE, alreadyLoaded.getStatus());
            // Another session moves the row after this transaction read it.
            jdbc.update("update inventory_items set status = 'EQUIPPED', equipped_row = 'PRACTICAL' where id = ?", id);

            List<InventoryItemEntity> locked = repository.lockByAccountId(owner);

            assertEquals(1, locked.size());
            assertEquals(ItemStatus.EQUIPPED, locked.get(0).getStatus());
        });
    }

    @Test
    void lockByAccountIdRequiresAnActiveTransaction() {
        UUID owner = account();
        insert(available(owner, 1, ApplicableChallengeScope.ALL));

        assertThrows(IllegalStateException.class, () -> repository.lockByAccountId(owner));
    }

    @Test
    void lockByAccountIdRejectsAReadOnlyTransaction() {
        UUID owner = account();
        insert(available(owner, 1, ApplicableChallengeScope.ALL));
        TransactionTemplate readOnly = new TransactionTemplate(manager);
        readOnly.setReadOnly(true);

        assertThrows(IllegalStateException.class,
                () -> readOnly.executeWithoutResult(status -> repository.lockByAccountId(owner)));
    }

    @Test
    void lockByAccountIdReturnsEveryStateOrderedByIdAndOnlyOfThatAccount() {
        UUID owner = account();
        UUID other = account();
        UUID first = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID second = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        UUID third = insert(available(owner, 1, ApplicableChallengeScope.ALL));
        insert(available(other, 1, ApplicableChallengeScope.ALL));
        transaction.executeWithoutResult(status -> repository.findById(second).orElseThrow().equip(EquipmentRow.PRACTICAL));

        List<InventoryItemEntity> locked = transaction.execute(status -> repository.lockByAccountId(owner));

        List<UUID> expected = List.of(first, second, third).stream().sorted(Comparator.comparing(UUID::toString))
                .toList();
        assertEquals(expected, locked.stream().map(InventoryItemEntity::getId).toList());
        assertTrue(locked.stream().allMatch(item -> item.getAccountId().equals(owner)));
        assertTrue(locked.stream().anyMatch(item -> item.getStatus() == ItemStatus.EQUIPPED));
    }

    @Test
    void lockByAccountIdOfAnAccountWithoutItemsIsEmpty() {
        UUID owner = account();

        assertTrue(transaction.execute(status -> repository.lockByAccountId(owner)).isEmpty());
    }

    @Test
    void lockByAccountIdHoldsTheLocksUntilTheTransactionEnds() throws SQLException {
        UUID owner = account();
        UUID id = insert(available(owner, 1, ApplicableChallengeScope.ALL));

        transaction.executeWithoutResult(status -> {
            repository.lockByAccountId(owner);

            assertThrows(SQLException.class, () -> updateFromAnotherSession(id));
        });

        assertEquals(1, updateFromAnotherSession(id));
    }

    /**
     * Runs the update on its own physical connection. A JdbcTemplate would reuse
     * the connection bound to the running transaction and never wait for its locks.
     */
    private int updateFromAnotherSession(UUID id) throws SQLException {
        try (Connection session = dataSource.getConnection();
             Statement setup = session.createStatement();
             PreparedStatement update = session.prepareStatement(
                     "update inventory_items set is_active = false where id = ?")) {
            setup.execute("set lock_timeout 300");
            update.setObject(1, id);
            return update.executeUpdate();
        }
    }

    private static List<UUID> idsOf(InventoryHistoryPage page) {
        return page.content().stream().map(InventoryItemHistoryView::itemInstanceId).toList();
    }

    private UUID insertCreatedAt(UUID owner, String orderId, String createdAt) {
        InventoryItemEntity item = InventoryItemEntity.create(owner, "system",
                new ItemSnapshot("cat-item-1", "Shield", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, orderId, 1, null, null, null, null, true));
        insert(item);
        jdbc.update("update inventory_items set created_datetime = ? where id = ?",
                OffsetDateTime.parse(createdAt), item.getId());
        return item.getId();
    }

    private UUID insert(InventoryItemEntity item) {
        transaction.executeWithoutResult(status -> repository.insert(item));
        return item.getId();
    }

    // One order per instance: an account cannot hold two instances of the same order.
    private static InventoryItemEntity available(UUID accountId, int maxCharges,
                                                 ApplicableChallengeScope scope) {
        return InventoryItemEntity.create(accountId, "system",
                new ItemSnapshot("cat-item-1", "Shield", "SHIELD", "ABSORB_FAILURE", scope,
                        UUID.randomUUID().toString(), maxCharges, null, null, null, null, true));
    }

    private UUID account() {
        UUID owner = UUID.randomUUID();
        jdbc.update("insert into student_accounts (id) values (?)", owner);
        return owner;
    }
}
