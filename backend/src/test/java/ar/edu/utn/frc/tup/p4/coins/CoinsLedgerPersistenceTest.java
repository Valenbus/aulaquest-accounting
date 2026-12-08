package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.support.CoinMovementSigns;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import testconfig.CoinsPersistenceConfiguration;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.lang.reflect.Method;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Real H2 tests for the coins ledger DDL, queries, foreign keys and append-only boundaries. */
@SpringJUnitConfig(CoinsPersistenceConfiguration.class)
class CoinsLedgerPersistenceTest {
    private final CoinsLedgerRepository repository;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final DataSource dataSource;

    @Autowired
    CoinsLedgerPersistenceTest(CoinsLedgerRepository coinsRepository, PlatformTransactionManager manager,
                               DataSource source) {
        repository = coinsRepository;
        transaction = new TransactionTemplate(manager);
        jdbc = new JdbcTemplate(source);
        dataSource = source;
    }

    @Test
    void roundTripPreservesExactValuesAndAuditIdentity() {
        UUID owner = account();
        UUID id = insert(credit(owner, new BigDecimal("25.50"), "challenge-1"));
        CoinsLedgerEntryEntity entry = repository.findById(id).orElseThrow();
        assertEquals(new BigDecimal("25.50"), entry.getAmount());
        assertEquals(new BigDecimal("25.50"), entry.getBalanceAfter());
        assertEquals(CoinMovementType.CHALLENGE_CREDIT, entry.getMovementType());
        assertTrue(entry.isActive());
        assertNull(entry.getPerformedByActorId());
        assertNull(entry.getReversionOfId());
        assertTrue(entry.getCreatedDatetime() != null);
        assertTrue(entry.getLastUpdatedDatetime() != null);
    }

    @Test
    void collectiveAndLosingBidDebitsPassTheMovementTypeCheck() {
        UUID owner = account();
        for (CoinMovementType movement : List.of(CoinMovementType.COLLECTIVE_PURCHASE_DEBIT,
                CoinMovementType.COLLECTIVE_FORFEIT_DEBIT, CoinMovementType.AUCTION_LOSING_BID_DEBIT)) {
            UUID id = insert(CoinsLedgerEntryEntity.record(UUID.randomUUID(), owner, new BigDecimal("-7.00"),
                    new BigDecimal("-7.00"), movement, "goal-" + movement, null, null, null, null, "system"));
            CoinsLedgerEntryEntity stored = repository.findById(id).orElseThrow();
            assertEquals(movement, stored.getMovementType());
            assertEquals(new BigDecimal("-7.00"), stored.getAmount());
        }
    }

    @Test
    void foreignKeyRejectsEntryWithoutAnExistingAccount() {
        UUID missing = UUID.fromString("00000000-0000-0000-0000-00000000abcd");
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(credit(missing, new BigDecimal("1.00"), "challenge-1")));
    }

    @Test
    void foreignKeyRejectsReversalOfAMissingOriginal() {
        UUID original = UUID.fromString("00000000-0000-0000-0000-00000000cafe");
        assertThrows(DataIntegrityViolationException.class, () -> insert(reversal(account(),
                original, new BigDecimal("-1.00"), "challenge-1")));
    }

    @Test
    void uniquenessRejectsASecondReversalOfTheSameOriginal() {
        UUID owner = account();
        UUID original = insert(credit(owner, new BigDecimal("100.00"), "challenge-1"));
        insert(reversal(owner, original, new BigDecimal("-100.00"), "challenge-1"));
        assertThrows(DataIntegrityViolationException.class,
                () -> insert(reversal(owner, original, new BigDecimal("-100.00"), "challenge-1")));
    }

    @Test
    void reversalSharesReferenceAndKeepsBothEntriesVisible() {
        UUID owner = account();
        UUID original = insert(credit(owner, new BigDecimal("100.00"), "challenge-42"));
        UUID reversalId = insert(reversal(owner, original, new BigDecimal("-100.00"), "challenge-42"));
        List<LedgerEntryView> rows = repository.findAccountPage(owner, null, null, 0, 100);
        assertEquals(2, rows.size());
        LedgerEntryView originalView = rows.stream()
                .filter(row -> row.id().equals(original)).findFirst().orElseThrow();
        LedgerEntryView reversalView = rows.stream()
                .filter(row -> row.id().equals(reversalId)).findFirst().orElseThrow();
        assertEquals("challenge-42", originalView.sourceReferenceId());
        assertEquals("challenge-42", reversalView.sourceReferenceId());
        assertEquals(reversalId, originalView.reversedByEntryId());
        assertEquals(original, reversalView.reversionOfId());
        assertNull(reversalView.reversedByEntryId());
    }

    @Test
    void pageOrdersByCreatedDatetimeDescendingWithStableIdTieBreak() {
        UUID owner = account();
        Instant shared = Instant.parse("2026-09-20T11:00:00Z");
        insertWithTimestamp(credit(owner, new BigDecimal("1.00"), "a"), Instant.parse("2026-09-20T10:00:00Z"));
        insertWithTimestamp(credit(owner, new BigDecimal("2.00"), "b"), shared);
        insertWithTimestamp(credit(owner, new BigDecimal("3.00"), "c"), shared);
        insertWithTimestamp(credit(owner, new BigDecimal("4.00"), "d"), Instant.parse("2026-09-20T12:00:00Z"));
        List<LedgerEntryView> rows = repository.findAccountPage(owner, null, null, 0, 100);
        assertEquals("d", rows.get(0).sourceReferenceId());
        for (int index = 1; index < rows.size(); index++) {
            LedgerEntryView previous = rows.get(index - 1);
            LedgerEntryView current = rows.get(index);
            int byCreated = previous.createdDatetime().compareTo(current.createdDatetime());
            assertTrue(byCreated >= 0, "create_datetime must not ascend in a page");
            if (byCreated == 0) {
                assertFalse(previous.id().toString().compareTo(current.id().toString()) < 0,
                        "tie " + previous.id() + " before " + current.id() + " must be id descending");
            }
        }
    }

    @Test
    void sumAmountIncludesCreditsDebitsAndReversalsWithTheirSigns() {
        UUID owner = account();
        UUID firstCredit = insert(credit(owner, new BigDecimal("100.00"), "challenge-1"));
        insert(credit(owner, new BigDecimal("25.50"), "challenge-2"));
        insert(debit(owner, new BigDecimal("40.00"), "order-7"));
        insert(reversal(owner, firstCredit, new BigDecimal("-100.00"), "challenge-1"));
        BigDecimal sum = repository.sumAmountByAccount(owner);
        assertEquals(0, new BigDecimal("-14.50").compareTo(sum));
    }

    @Test
    void existsChallengeCreditLooksAtTheAccountTheAttemptAndTheMovementType() {
        UUID owner = account();
        UUID other = account();
        UUID original = insert(credit(owner, new BigDecimal("10.00"), "attempt-1"));
        insert(debit(owner, new BigDecimal("5.00"), "attempt-2"));
        insert(reversal(owner, original, new BigDecimal("-10.00"), "attempt-1"));

        assertTrue(repository.existsChallengeCredit(owner, "attempt-1"));
        assertFalse(repository.existsChallengeCredit(other, "attempt-1"), "another account");
        assertFalse(repository.existsChallengeCredit(owner, "attempt-3"), "another attempt");
        assertFalse(repository.existsChallengeCredit(owner, "attempt-2"), "a debit is not a credit");
    }

    @Test
    void sumIsZeroForAnAccountWithoutEntries() {
        assertEquals(0, BigDecimal.ZERO.compareTo(repository.sumAmountByAccount(account())));
    }

    @Test
    void pageAndCountApplyTheSameInclusiveFromExclusiveToWindow() {
        UUID owner = account();
        insertWithTimestamp(credit(owner, new BigDecimal("1.00"), "a"), Instant.parse("2026-09-20T09:00:00Z"));
        insertWithTimestamp(credit(owner, new BigDecimal("2.00"), "b"), Instant.parse("2026-09-20T10:00:00Z"));
        insertWithTimestamp(credit(owner, new BigDecimal("3.00"), "c"), Instant.parse("2026-09-20T11:00:00Z"));
        Instant from = Instant.parse("2026-09-20T10:00:00Z");
        Instant to = Instant.parse("2026-09-20T11:00:00Z");
        assertEquals(1, repository.countAccountEntries(owner, from, to));
        assertEquals(1, repository.findAccountPage(owner, from, to, 0, 100).size());
        assertEquals(2, repository.countAccountEntries(owner, from, null));
        assertEquals(2, repository.countAccountEntries(owner, null, Instant.parse("2026-09-20T10:30:00Z")));
    }

    @Test
    void pageSlicesByPageNumberAndSize() {
        UUID owner = account();
        for (int index = 0; index < 4; index++) {
            insert(credit(owner, new BigDecimal("1.00"), "challenge-" + index));
        }
        assertEquals(4, repository.countAccountEntries(owner, null, null));
        assertEquals(2, repository.findAccountPage(owner, null, null, 0, 2).size());
        assertEquals(2, repository.findAccountPage(owner, null, null, 1, 2).size());
        assertEquals(0, repository.findAccountPage(owner, null, null, 2, 2).size());
        assertThrows(IllegalArgumentException.class, () -> repository.findAccountPage(owner, null, null, 0, 0));
    }

    @Test
    void reversalLookupFindsTheCompensatingEntryAndHoldsItsRowLock() {
        UUID owner = account();
        UUID original = insert(credit(owner, new BigDecimal("100.00"), "challenge-1"));
        UUID reversalId = insert(reversal(owner, original, new BigDecimal("-100.00"), "challenge-1"));

        transaction.executeWithoutResult(status -> {
            assertEquals(reversalId,
                    repository.findByReversionOfIdForUpdate(original).orElseThrow().getId());
            assertThrows(SQLException.class, () -> lockFromAnotherConnection(reversalId),
                    "a plain read would not keep the row locked for a second locker");
        });
    }

    @Test
    void reversalLookupRequiresAnActiveWritableTransaction() {
        assertThrows(IllegalStateException.class,
                () -> repository.findByReversionOfIdForUpdate(UUID.randomUUID()));
    }

    @Test
    void insertRequiresAnActiveWritableTransaction() {
        assertThrows(IllegalStateException.class,
                () -> repository.insert(credit(account(), new BigDecimal("1.00"), "challenge-1")));
    }

    @Test
    void repositoryInterfaceExposesNoMutableOperation() {
        for (Method method : CoinsLedgerRepository.class.getDeclaredMethods()) {
            String name = method.getName();
            assertFalse(name.startsWith("delete") || name.startsWith("update")
                    || name.startsWith("remove") || name.startsWith("save")
                    || name.startsWith("set"), "Mutable operation exposed: " + name);
        }
    }

    /**
     * chk_coins_ledgers_amount_sign is a hand copy of validateSign: every movement type, in both
     * signs, is accepted by the schema exactly when the entity accepts it.
     */
    @Test
    void theSignCheckAgreesWithTheEntityForEveryMovementType() {
        UUID owner = account();
        for (CoinMovementType movement : CoinMovementType.values()) {
            for (int signum : new int[] {1, -1}) {
                String label = movement + " with sign " + signum;
                if (CoinMovementSigns.entityAccepts(movement, signum)) {
                    UUID original = insert(credit(owner, BigDecimal.ONE, UUID.randomUUID().toString()));
                    UUID id = insert(CoinMovementSigns.entry(owner, movement, signum, original));
                    assertEquals(movement, repository.findById(id).orElseThrow().getMovementType(), label);
                } else {
                    DataAccessException rejected = assertThrows(DataAccessException.class,
                            () -> rawInsertWithSign(owner, movement, signum), label);
                    assertTrue(String.valueOf(rejected.getMessage()).toLowerCase(Locale.ROOT)
                            .contains("chk_coins_ledgers_amount_sign"), label + ": " + rejected.getMessage());
                }
            }
        }
    }

    /** Raw insert of a movement that is not a reversal, with an actor when its type needs one. */
    private void rawInsertWithSign(UUID owner, CoinMovementType movement, int signum) {
        boolean withActor = movement.isManualGrant();
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        BigDecimal amount = BigDecimal.valueOf(signum).setScale(2);
        jdbc.update("insert into coins_ledgers (id, account_id, amount, balance_after, movement_type, "
                        + "source_reference_id, performed_by_actor_id, performed_by_actor_role, description, "
                        + "created_datetime, created_user, last_updated_datetime, last_updated_user, is_active) "
                        + "values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'system', ?, 'system', true)",
                UUID.randomUUID().toString(), owner.toString(), amount, amount, movement.name(),
                UUID.randomUUID().toString(), withActor ? CoinMovementSigns.ACTOR.toString() : null,
                withActor ? CoinMovementSigns.ROLE.name() : null, withActor ? CoinMovementSigns.NOTE : null,
                now, now);
    }

    /**
     * Tries to lock the row from a raw connection of its own, outside the Spring-bound one,
     * with a short lock timeout so a held lock fails fast instead of waiting.
     */
    private void lockFromAnotherConnection(UUID entryId) throws SQLException {
        try (Connection other = dataSource.getConnection();
             Statement timeout = other.createStatement();
             PreparedStatement lock = other.prepareStatement(
                     "select id from coins_ledgers where id = ? for update")) {
            other.setAutoCommit(false);
            timeout.execute("SET LOCK_TIMEOUT 200");
            lock.setObject(1, entryId);
            lock.executeQuery().close();
            other.rollback();
        }
    }

    private UUID insert(CoinsLedgerEntryEntity entry) {
        transaction.executeWithoutResult(status -> repository.insert(entry));
        return entry.getId();
    }

    private void insertWithTimestamp(CoinsLedgerEntryEntity entry, Instant instant) {
        insert(entry);
        jdbc.update("update coins_ledgers set created_datetime = ? where id = ?",
                OffsetDateTime.ofInstant(instant, ZoneOffset.UTC), entry.getId());
    }

    private static CoinsLedgerEntryEntity credit(UUID owner, BigDecimal amount, String reference) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), owner, amount, amount,
                CoinMovementType.CHALLENGE_CREDIT, reference, null, null, null, null, "system");
    }

    private static CoinsLedgerEntryEntity debit(UUID owner, BigDecimal magnitude, String order) {
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), owner, magnitude.negate(), magnitude.negate(),
                CoinMovementType.DIRECT_PURCHASE_DEBIT, order, null, null, null, null, "system");
    }

    private static CoinsLedgerEntryEntity reversal(UUID owner, UUID original, BigDecimal compensating,
                                                   String reference) {
        UUID admin = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
        return CoinsLedgerEntryEntity.record(UUID.randomUUID(), owner, compensating, compensating,
                CoinMovementType.COINS_REVERSAL, reference, original, admin,
                ActorRole.ADMIN, "audit reason", "system");
    }

    private UUID account() {
        UUID owner = UUID.randomUUID();
        jdbc.update("insert into student_accounts (id) values (?)", owner);
        return owner;
    }
}
