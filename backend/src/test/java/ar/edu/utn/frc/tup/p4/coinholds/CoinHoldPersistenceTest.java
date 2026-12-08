package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.CoinHoldsPersistenceConfiguration;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 tests for the coin_holds DDL, queries, locks and the no-delete boundary. */
@SpringJUnitConfig(CoinHoldsPersistenceConfiguration.class)
class CoinHoldPersistenceTest {
    private static final String SYSTEM = "00000000-0000-0000-0000-00000000c0de";
    /** Only the expiration test may leave PENDING holds before this instant: that query spans all accounts. */
    private static final Instant PAST = Instant.parse("2020-01-01T00:00:00Z");
    private static final Instant SOONER = Instant.parse("2098-01-01T00:00:00Z");
    private static final Instant FUTURE = Instant.parse("2099-01-01T00:00:00Z");

    private final CoinHoldRepository repository;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;
    /** A second, independent transaction, to change a hold while another one holds a stale copy. */
    private final TransactionTemplate otherTransaction;

    @Autowired
    CoinHoldPersistenceTest(CoinHoldRepository holdRepository, PlatformTransactionManager manager,
                            DataSource source) {
        repository = holdRepository;
        transaction = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(source);
        dataSource = source;
        otherTransaction = new TransactionTemplate(manager);
        otherTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Test
    void roundTripPreservesExactValuesAndStoresIdentifiersAsText() {
        UUID account = account();
        CoinHoldEntity hold = insert(hold(account, "order-1", HoldOrderType.AUCTION_BID, "10.50", FUTURE));
        CoinHoldEntity read = repository.findById(hold.getId()).orElseThrow();
        assertEquals(account, read.getAccountId());
        assertEquals("student-1", read.getStudentId());
        assertEquals("course-1", read.getCourseId());
        assertEquals("order-1", read.getOrderId());
        assertEquals(HoldOrderType.AUCTION_BID, read.getOrderType());
        assertEquals(new BigDecimal("10.50"), read.getAmount());
        assertEquals(HoldStatus.PENDING, read.getStatus());
        assertEquals(FUTURE, read.getExpiresAt());
        assertNull(read.getReleaseReason());
        assertTrue(read.isActive());
        assertNotNull(read.getCreatedDatetime());
        assertNotNull(read.getLastUpdatedDatetime());
        assertEquals(account.toString(), jdbc.queryForObject(
                "select account_id from coin_holds where id = ?", String.class, hold.getId().toString()));
    }

    @Test
    void thePurchaseReferenceIsStoredAndReadBack() {
        UUID account = account();
        CoinHoldEntity hold = insert(CoinHoldEntity.create(new HoldOwner(account, "student-1", "course-1"),
                new HoldOrder("order-ai", HoldOrderType.DIRECT_PURCHASE, new BigDecimal("40.00"),
                        new HoldPurchaseReference("1234", 50)), FUTURE, SYSTEM));

        CoinHoldEntity read = repository.findById(hold.getId()).orElseThrow();
        assertEquals("1234", read.getOfferId());
        assertEquals(50, read.getCreditsQuantity());
        CoinHoldEntity plain = insert(hold(account, "order-2", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE));
        assertNull(repository.findById(plain.getId()).orElseThrow().getOfferId());
        assertNull(repository.findById(plain.getId()).orElseThrow().getCreditsQuantity());
    }

    // The columns are DATETIME(6): HOLD_CREATED publishes created_at from memory,
    // so the value must already be the microsecond the row keeps.
    @Test
    void auditTimestampsAreTruncatedToTheMicrosecondOnCreateAndUpdate() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.AUCTION_BID, "10.00", FUTURE));
        assertEquals(0, hold.getCreatedDatetime().getNano() % 1_000, "created_datetime in memory");
        assertEquals(hold.getCreatedDatetime(), hold.getLastUpdatedDatetime());

        change(hold.getId(), locked -> locked.increaseTo(new BigDecimal("12.00"), SYSTEM));

        CoinHoldEntity read = repository.findById(hold.getId()).orElseThrow();
        assertEquals(hold.getCreatedDatetime(), read.getCreatedDatetime());
        assertEquals(0, read.getLastUpdatedDatetime().getNano() % 1_000, "last_updated_datetime");
    }

    // entity_version (Meli, PR #31): starts at 0 and every committed change bumps it.
    @Test
    void aNewHoldStartsAtVersionZeroAndEachCommittedChangeBumpsIt() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.AUCTION_BID, "10.00", FUTURE));
        assertEquals(0L, hold.getEntityVersion());

        change(hold.getId(), locked -> locked.increaseTo(new BigDecimal("12.00"), SYSTEM));
        change(hold.getId(), locked -> locked.release(HoldReleaseReason.AUCTION_LOST, SYSTEM));

        assertEquals(2L, repository.findById(hold.getId()).orElseThrow().getEntityVersion());
        assertEquals(2L, jdbc.queryForObject("select entity_version from coin_holds where id = ?", Long.class,
                hold.getId().toString()));
    }

    // A copy read without the lock cannot overwrite a change committed meanwhile: the
    // write fails instead of silently losing the other change.
    @Test
    void aWriteOverAStaleCopyFailsInsteadOfOverwritingTheOtherChange() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.AUCTION_BID, "10.00", FUTURE));

        assertThrows(ObjectOptimisticLockingFailureException.class, () -> transaction.executeWithoutResult(status -> {
            CoinHoldEntity stale = repository.findById(hold.getId()).orElseThrow();
            otherTransaction.executeWithoutResult(other -> repository.lockById(hold.getId()).orElseThrow()
                    .release(HoldReleaseReason.AUCTION_CANCELLED, SYSTEM));
            stale.increaseTo(new BigDecimal("15.00"), SYSTEM);
        }));

        CoinHoldEntity read = repository.findById(hold.getId()).orElseThrow();
        assertEquals(HoldStatus.RELEASED, read.getStatus());
        assertEquals(new BigDecimal("10.00"), read.getAmount());
        assertEquals(1L, read.getEntityVersion());
    }

    @Test
    void transitionsOfALockedHoldAreFlushedOnCommit() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.AUCTION_BID, "10.00", FUTURE));
        change(hold.getId(), locked -> locked.increaseTo(new BigDecimal("12.00"), SYSTEM));
        change(hold.getId(), locked -> locked.release(HoldReleaseReason.AUCTION_LOST, SYSTEM));
        CoinHoldEntity read = repository.findById(hold.getId()).orElseThrow();
        assertEquals(new BigDecimal("12.00"), read.getAmount());
        assertEquals(HoldStatus.RELEASED, read.getStatus());
        assertEquals(HoldReleaseReason.AUCTION_LOST, read.getReleaseReason());
    }

    @Test
    void uniquenessRejectsASecondHoldForTheSameOrderEvenAfterRelease() {
        UUID account = account();
        CoinHoldEntity first = insert(hold(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "5.00", FUTURE));
        change(first.getId(), locked -> locked.release(HoldReleaseReason.PURCHASE_NOT_COMPLETED, SYSTEM));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(hold(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "5.00", FUTURE)));
    }

    @Test
    void sameOrderIdentifierIsAllowedForADifferentAccount() {
        insert(hold(account(), "shared-order", HoldOrderType.AUCTION_BID, "5.00", FUTURE));
        insert(hold(account(), "shared-order", HoldOrderType.AUCTION_BID, "6.00", FUTURE));
        assertEquals(2, repository.findPendingIdsByOrder("shared-order").size());
    }

    // UNIQUE(account_id, order_id) is per account: every contributor of a collective
    // goal holds the goal's order_id, and each one still has a single hold.
    @Test
    void severalAccountsContributeToTheSameCollectiveGoalWithOneHoldEach() {
        UUID first = account();
        insert(hold(first, "goal-1", HoldOrderType.COLLECTIVE_PURCHASE, "5.00", FUTURE));
        insert(hold(account(), "goal-1", HoldOrderType.COLLECTIVE_PURCHASE, "6.00", FUTURE));
        insert(hold(account(), "goal-1", HoldOrderType.COLLECTIVE_PURCHASE, "7.00", FUTURE));

        assertEquals(3, repository.findPendingIdsByOrder("goal-1").size());
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(hold(first, "goal-1", HoldOrderType.COLLECTIVE_PURCHASE, "1.00", FUTURE)));
    }

    @Test
    void foreignKeyRejectsAHoldWithoutAnExistingAccount() {
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(hold(UUID.randomUUID(), "order-1", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE)));
    }

    @Test
    void checkRejectsAReleaseReasonThatDoesNotMatchTheStatus() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE));
        String id = hold.getId().toString();
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update coin_holds set status = 'RELEASED' where id = ?", id));
        assertThrows(DataIntegrityViolationException.class,
                () -> jdbc.update("update coin_holds set release_reason = 'TTL_EXPIRED' where id = ?", id));
    }

    @Test
    void findByAccountAndOrderReturnsTheHoldInAnyStatus() {
        UUID account = account();
        CoinHoldEntity hold = insert(hold(account, "order-1", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE));
        change(hold.getId(), locked -> locked.commit(SYSTEM));
        assertEquals(hold.getId(), repository.findByAccountAndOrder(account, "order-1").orElseThrow().getId());
        assertTrue(repository.findByAccountAndOrder(account, "order-2").isEmpty());
        assertTrue(repository.findByAccountAndOrder(account(), "order-1").isEmpty());
    }

    @Test
    void findPendingByAccountSkipsResolvedHoldsAndOtherAccounts() {
        UUID account = account();
        CoinHoldEntity later = insert(hold(account, "order-1", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        CoinHoldEntity sooner = insert(hold(account, "order-2", HoldOrderType.AUCTION_BID, "1.00", SOONER));
        CoinHoldEntity committed = insert(hold(account, "order-3", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        change(committed.getId(), locked -> locked.commit(SYSTEM));
        insert(hold(account(), "order-4", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        List<CoinHoldEntity> pending = repository.findPendingByAccount(account);
        assertEquals(List.of(sooner.getId(), later.getId()), pending.stream().map(CoinHoldEntity::getId).toList());
    }

    @Test
    void lockPendingByAccountReturnsOnlyPendingHoldsAndKeepsThemLocked() {
        UUID account = account();
        CoinHoldEntity pending = insert(hold(account, "order-1", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        CoinHoldEntity released = insert(hold(account, "order-2", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        change(released.getId(), locked -> locked.release(HoldReleaseReason.AUCTION_CANCELLED, SYSTEM));
        transaction.executeWithoutResult(status -> {
            List<CoinHoldEntity> locked = repository.lockPendingByAccount(account);
            assertEquals(List.of(pending.getId()), locked.stream().map(CoinHoldEntity::getId).toList());
            assertThrows(SQLException.class, () -> lockFromAnotherConnection(pending.getId()),
                    "a plain read would not keep the row locked for a second locker");
        });
    }

    @Test
    void lockByIdKeepsTheRowLockedUntilTheTransactionEnds() {
        CoinHoldEntity hold = insert(hold(account(), "order-1", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE));
        transaction.executeWithoutResult(status -> {
            assertEquals(hold.getId(), repository.lockById(hold.getId()).orElseThrow().getId());
            assertThrows(SQLException.class, () -> lockFromAnotherConnection(hold.getId()));
        });
        Boolean missing = transaction.execute(status -> repository.lockById(UUID.randomUUID()).isEmpty());
        assertEquals(Boolean.TRUE, missing);
    }

    @Test
    void findPendingIdsByOrderSpansAccountsAndSkipsResolvedHolds() {
        CoinHoldEntity first = insert(hold(account(), "auction-1", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        CoinHoldEntity second = insert(hold(account(), "auction-1", HoldOrderType.AUCTION_BID, "2.00", FUTURE));
        CoinHoldEntity lost = insert(hold(account(), "auction-1", HoldOrderType.AUCTION_BID, "3.00", FUTURE));
        change(lost.getId(), locked -> locked.release(HoldReleaseReason.AUCTION_LOST, SYSTEM));
        insert(hold(account(), "auction-2", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        List<UUID> ids = repository.findPendingIdsByOrder("auction-1");
        assertEquals(2, ids.size());
        assertTrue(ids.containsAll(List.of(first.getId(), second.getId())));
    }

    // Locks are taken account by account, so the order is account first and then id.
    // The H2 database is shared by the class: the order id is unique to this test.
    @Test
    void findPendingByCourseOrderKeepsTheCourseAndPendingHoldsOrderedByAccount() {
        String order = UUID.randomUUID().toString();
        CoinHoldEntity first = insert(hold(account(), order, HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        CoinHoldEntity second = insert(hold(account(), order, HoldOrderType.AUCTION_BID, "2.00", FUTURE));
        CoinHoldEntity lost = insert(hold(account(), order, HoldOrderType.AUCTION_BID, "3.00", FUTURE));
        change(lost.getId(), locked -> locked.release(HoldReleaseReason.AUCTION_LOST, SYSTEM));
        insert(CoinHoldEntity.create(new HoldOwner(account(), "student-1", "course-2"),
                new HoldOrder(order, HoldOrderType.AUCTION_BID, new BigDecimal("4.00")), FUTURE, SYSTEM));

        List<UUID> found = repository.findPendingByCourseOrder("course-1", order).stream()
                .map(CoinHoldEntity::getId).toList();

        // CHAR(36) columns sort as text, not as java.util.UUID does.
        List<CoinHoldEntity> expected = new ArrayList<>(List.of(first, second));
        expected.sort(Comparator.comparing((CoinHoldEntity hold) -> hold.getAccountId().toString())
                .thenComparing(hold -> hold.getId().toString()));
        assertEquals(expected.stream().map(CoinHoldEntity::getId).toList(), found);
    }

    @Test
    void anExtendedExpirationIsFlushedOnCommit() {
        CoinHoldEntity hold = insert(hold(account(), UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID,
                "1.00", SOONER));

        change(hold.getId(), locked -> locked.extendExpiration(FUTURE, SYSTEM));

        assertEquals(FUTURE, repository.findById(hold.getId()).orElseThrow().getExpiresAt());
    }

    @Test
    void findExpiredPendingIdsTakesABoundedBatchOldestFirst() {
        UUID account = account();
        CoinHoldEntity oldest = insert(hold(account, "order-1", HoldOrderType.AUCTION_BID, "1.00",
                Instant.parse("2020-01-01T00:00:00Z")));
        CoinHoldEntity older = insert(hold(account, "order-2", HoldOrderType.AUCTION_BID, "1.00",
                Instant.parse("2020-06-01T00:00:00Z")));
        insert(hold(account, "order-3", HoldOrderType.AUCTION_BID, "1.00", Instant.parse("2020-12-01T00:00:00Z")));
        insert(hold(account, "order-4", HoldOrderType.AUCTION_BID, "1.00", FUTURE));
        CoinHoldEntity committed = insert(hold(account, "order-5", HoldOrderType.AUCTION_BID, "1.00", PAST));
        change(committed.getId(), locked -> locked.commit(SYSTEM));
        Instant now = Instant.parse("2026-09-24T00:00:00Z");
        assertEquals(List.of(oldest.getId(), older.getId()), repository.findExpiredPendingIds(now, 2));
        assertEquals(3, repository.findExpiredPendingIds(now, 100).size());
        assertThrows(IllegalArgumentException.class, () -> repository.findExpiredPendingIds(now, 0));
    }

    @Test
    void writeOperationsRequireAnActiveWritableTransaction() {
        CoinHoldEntity hold = hold(account(), "order-1", HoldOrderType.DIRECT_PURCHASE, "1.00", FUTURE);
        assertThrows(IllegalStateException.class, () -> repository.insert(hold));
        assertThrows(IllegalStateException.class, () -> repository.lockById(UUID.randomUUID()));
        assertThrows(IllegalStateException.class, () -> repository.lockPendingByAccount(UUID.randomUUID()));
    }

    @Test
    void repositoryInterfaceExposesNoDeleteOrMergeOperation() {
        for (Method method : CoinHoldRepository.class.getDeclaredMethods()) {
            String name = method.getName();
            assertFalse(name.startsWith("delete") || name.startsWith("remove")
                    || name.startsWith("save") || name.startsWith("merge")
                    || name.startsWith("update"), "Mutable operation exposed: " + name);
        }
    }

    /**
     * Tries to lock the row from a raw connection of its own, outside the Spring-bound one,
     * with a short lock timeout so a held lock fails fast instead of waiting.
     */
    private void lockFromAnotherConnection(UUID holdId) throws SQLException {
        try (Connection other = dataSource.getConnection();
             Statement timeout = other.createStatement();
             PreparedStatement lock = other.prepareStatement(
                     "select id from coin_holds where id = ? for update")) {
            other.setAutoCommit(false);
            timeout.execute("SET LOCK_TIMEOUT 200");
            lock.setString(1, holdId.toString());
            lock.executeQuery().close();
            other.rollback();
        }
    }

    private UUID account() {
        UUID id = UUID.randomUUID();
        jdbc.update("insert into student_accounts (id) values (?)", id.toString());
        return id;
    }

    private CoinHoldEntity insert(CoinHoldEntity hold) {
        transaction.executeWithoutResult(status -> repository.insert(hold));
        return hold;
    }

    private void change(UUID holdId, Consumer<CoinHoldEntity> transition) {
        transaction.executeWithoutResult(status -> transition.accept(repository.lockById(holdId).orElseThrow()));
    }

    private static CoinHoldEntity hold(UUID account, String order, HoldOrderType type, String amount,
                                       Instant expiration) {
        return CoinHoldEntity.create(new HoldOwner(account, "student-1", "course-1"),
                new HoldOrder(order, type, new BigDecimal(amount)), expiration, SYSTEM);
    }
}
