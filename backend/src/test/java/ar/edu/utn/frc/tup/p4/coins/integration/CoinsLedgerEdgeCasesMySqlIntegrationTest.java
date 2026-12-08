package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChallengeCreditAlreadyAppliedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidLedgerAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalOfReversalNotAllowedException;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.ChallengeAdjustmentService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.support.CoinMovementSigns;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Edge cases of the coins ledger against the real MySQL and the real services: what a rejected
 * operation leaves behind, what happens when several writers hit one account at once, and the
 * invariants that must hold after any sequence of operations (the persisted balance is the sum of
 * the ledger, and the reconciliation agrees). The last group states what the database itself does
 * not enforce yet.
 */
@TestPropertySource(properties = {"app.coins.writer.enabled=true", "app.coins.reconciliation.enabled=true"})
class CoinsLedgerEdgeCasesMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final UUID ADMIN = UUID.fromString(USER);
    private static final int THREADS = 8;
    private static final long TIMEOUT_SECONDS = 60;

    @Autowired
    private CoinsCreditService creditService;
    @Autowired
    private ChallengeAdjustmentService adjustmentService;
    @Autowired
    private LedgerReversalService reversalService;
    @Autowired
    private BalanceReconciliationService reconciliation;

    /** The isolation the real flows use: the challenge resolution and the reversal handler. */
    private TransactionTemplate readCommitted() {
        TransactionTemplate template = new TransactionTemplate(transactionTemplate.getTransactionManager());
        template.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return template;
    }

    // ---- a rejected operation leaves nothing behind ----

    @Test
    void aCreditWithMoreThanTwoDecimalsIsRejectedAndLeavesNoTrace() {
        UUID account = newAccount();

        // The raw failure comes from the account entity, before the ledger: what matters is that nothing stays.
        assertThrows(RuntimeException.class, () -> credit(account, "att-scale", "10.005"));

        assertNothingWritten(account);
    }

    @Test
    void aCreditThatWouldOverflowTheBalanceColumnIsRejectedAndRolledBack() {
        UUID account = newAccount();
        credit(account, "att-near-max", "9999999999.00");

        assertThrows(RuntimeException.class, () -> credit(account, "att-overflow", "1.00"));

        assertEquals(0, new BigDecimal("9999999999.00").compareTo(persistedBalance(account)));
        assertEquals(1, ledgerRows(account));
        assertConsistent(account);
    }

    @Test
    void aCreditWithAnAttemptIdLongerThanTheColumnIsRejectedAndRolledBack() {
        UUID account = newAccount();
        String tooLong = "a".repeat(37);

        assertThrows(IllegalArgumentException.class, () -> credit(account, tooLong, "10.00"));

        assertNothingWritten(account);
    }

    @Test
    void aCreditWithABlankAttemptIdIsRejectedAndRolledBack() {
        UUID account = newAccount();

        assertThrows(IllegalArgumentException.class, () -> credit(account, "   ", "10.00"));

        assertNothingWritten(account);
    }

    @Test
    void anAttemptIdOfExactlyTheColumnLengthIsAccepted() {
        UUID account = newAccount();

        credit(account, "a".repeat(36), "10.00");

        assertEquals(1, ledgerRows(account));
        assertConsistent(account);
    }

    @Test
    void anAdjustmentWithMoreThanTwoDecimalsIsRejectedAndLeavesNoTrace() {
        UUID account = newAccount();

        assertThrows(InvalidLedgerAmountException.class, () -> adjust(account, "att-adj-scale", "5.001"));

        assertNothingWritten(account);
    }

    @Test
    void aReasonLongerThanTheColumnIsRejectedAsABusinessErrorAndRolledBack() {
        UUID account = newAccount();
        credit(account, "att-reason", "50.00");
        UUID original = onlyEntryOf(account);

        assertThrows(RuntimeException.class, () -> reverse(original, "x".repeat(101)));

        assertEquals(1, ledgerRows(account));
        assertEquals(0, new BigDecimal("50.00").compareTo(persistedBalance(account)));
    }

    // ---- many writers on one account ----

    @Test
    void severalWritersCreditingTheSameAttemptAtOnceProduceOneCreditAndNoDoubleSpend() throws Exception {
        UUID account = newAccount();

        List<Object> outcomes = runConcurrently(THREADS, index -> () -> credit(account, "att-race", "30.00"));

        assertEquals(1, outcomes.stream().filter(outcome -> outcome == null).count(), "exactly one writer wins");
        outcomes.stream().filter(outcome -> outcome != null).forEach(outcome -> assertTrue(
                outcome instanceof ChallengeCreditAlreadyAppliedException, "unexpected failure: " + outcome));
        assertEquals(1, ledgerRows(account));
        assertEquals(0, new BigDecimal("30.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void severalWritersCreditingDifferentAttemptsAtOnceLoseNoUpdate() throws Exception {
        UUID account = newAccount();

        List<Object> outcomes = runConcurrently(THREADS,
                index -> () -> credit(account, "att-parallel-" + index, "10.00"));

        outcomes.forEach(outcome -> assertNull(outcome, "no writer may fail: " + outcome));
        assertEquals(THREADS, ledgerRows(account));
        assertEquals(0, new BigDecimal("80.00").compareTo(persistedBalance(account)));
        List<BigDecimal> balances = jdbcTemplate.queryForList(
                "SELECT balance_after FROM coins_ledgers WHERE account_id = ? ORDER BY balance_after",
                BigDecimal.class, account.toString());
        for (int index = 0; index < THREADS; index++) {
            assertEquals(0, new BigDecimal(10 * (index + 1)).compareTo(balances.get(index)),
                    "every entry saw the balance left by the one before it");
        }
        assertConsistent(account);
    }

    @Test
    void severalWritersReversingTheSameEntryAtOnceProduceOneReversal() throws Exception {
        UUID account = newAccount();
        credit(account, "att-rev-race", "40.00");
        UUID original = onlyEntryOf(account);

        List<Object> outcomes = runConcurrently(THREADS, index -> () -> reverse(original, "double click"));

        assertEquals(1, outcomes.stream().filter(outcome -> outcome == null).count(), "exactly one reversal");
        outcomes.stream().filter(outcome -> outcome != null).forEach(outcome -> assertTrue(
                outcome instanceof DuplicateReversalException, "unexpected failure: " + outcome));
        assertEquals(2, ledgerRows(account));
        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void creditsAdjustmentsAndReversalsMixedAtOnceKeepTheBalanceEqualToTheLedger() throws Exception {
        UUID account = newAccount();
        for (int index = 0; index < 4; index++) {
            credit(account, "att-seed-" + index, "100.00");
        }
        List<UUID> seeded = new ArrayList<>(jdbcTemplate.queryForList(
                "SELECT id FROM coins_ledgers WHERE account_id = ?", String.class, account.toString())
                .stream().map(UUID::fromString).toList());

        List<Object> outcomes = runConcurrently(THREADS, index -> () -> {
            switch (index % 4) {
                case 0 -> credit(account, "att-mixed-" + index, "7.25");
                case 1 -> adjust(account, "att-seed-0", "-3.10");
                case 2 -> adjust(account, "att-seed-1", "2.40");
                default -> reverse(seeded.get(index / 4), "mixed");
            }
        });

        outcomes.forEach(outcome -> assertNull(outcome, "no operation may fail: " + outcome));
        assertConsistent(account);
    }

    // ---- sequences of operations ----

    @Test
    void aReversalMayLeaveANegativeBalanceAndTheNextCreditStillAddsUp() {
        UUID account = newAccount();
        credit(account, "att-negative", "100.00");
        adjust(account, "att-negative", "-100.00");
        // Spend everything, then reverse the credit: the balance goes below zero.
        UUID credit = onlyCreditOf(account);

        reverse(credit, "credit was wrong");

        assertEquals(0, new BigDecimal("-100.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
        credit(account, "att-after-debt", "30.00");
        assertEquals(0, new BigDecimal("-70.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void aHundredCreditsOfOneCentAddUpExactlyWithoutRoundingDrift() {
        UUID account = newAccount();

        for (int index = 0; index < 100; index++) {
            credit(account, "att-cent-" + index, "0.01");
        }

        assertEquals(0, new BigDecimal("1.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void aSecondReversalAndTheReversalOfAReversalAreRejectedWithoutChangingAnything() {
        UUID account = newAccount();
        credit(account, "att-twice", "20.00");
        UUID original = onlyEntryOf(account);
        reverse(original, "first");
        UUID reversal = UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM coins_ledgers WHERE reversion_of_id = ?", String.class, original.toString()));

        assertThrows(DuplicateReversalException.class, () -> reverse(original, "second"));
        assertThrows(ReversalOfReversalNotAllowedException.class, () -> reverse(reversal, "undo the undo"));

        assertEquals(2, ledgerRows(account));
        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void theBalanceStaysEqualToTheLedgerAfterAnyRandomSequenceOfOperations() {
        UUID account = newAccount();
        Random random = new Random(20261027L);
        List<String> attempts = new ArrayList<>();

        for (int step = 0; step < 150; step++) {
            int dice = random.nextInt(100);
            CoinsLedgerEntryEntity written = null;
            if (dice < 40 || attempts.isEmpty()) {
                String attempt = "att-rnd-" + step;
                written = credit(account, attempt, money(random, 1, 99_999));
                attempts.add(attempt);
            } else if (dice < 65) {
                String sign = random.nextBoolean() ? "" : "-";
                written = adjust(account, attempts.get(random.nextInt(attempts.size())),
                        sign + money(random, 1, 50_000));
            } else if (dice < 90) {
                written = reverseARandomEligibleEntry(account, random);
            } else if (dice < 95) {
                reverseTwice(account, random);
            } else {
                reverseAReversal(account, random);
            }
            if (written != null) {
                assertEquals(0, persistedBalance(account).compareTo(written.getBalanceAfter()),
                        "the entry just written must show the balance the account has now");
            }
            assertConsistent(account);
        }
    }

    @Test
    void aBatchReversalWithARepeatedEntryWritesNothing() {
        UUID account = newAccount();
        credit(account, "att-dup", "100.00");
        UUID original = onlyEntryOf(account);

        assertThrows(RuntimeException.class, () -> readCommitted().executeWithoutResult(status ->
                reversalService.reverseChallengeTransactions(List.of(original, original), ADMIN, ActorRole.ADMIN,
                        "repeated")));

        assertEquals(1, ledgerRows(account));
        assertEquals(0, new BigDecimal("100.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void reversingAnAttemptWithItsAdjustmentsRestoresTheBalanceItHadBefore() {
        UUID account = newAccount();
        credit(account, "att-whole", "100.00");
        adjust(account, "att-whole", "5.00");
        adjust(account, "att-whole", "-2.50");
        assertEquals(0, new BigDecimal("102.50").compareTo(persistedBalance(account)));

        readCommitted().executeWithoutResult(status -> {
            List<UUID> ids = reversalService.findChallengeAcreditations(account, "att-whole").stream()
                    .map(entry -> entry.getId()).toList();
            reversalService.reverseChallengeTransactions(ids, ADMIN, ActorRole.ADMIN, "attempt reversed");
        });

        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(account)));
        assertEquals(6, ledgerRows(account));
        assertConsistent(account);
    }

    // ---- what the database itself enforces ----

    /*
     * HARDENING (V20261117184244__ledgers_db_immutability.sql). The rules of
     * CoinsLedgerEntryEntity.record also hold in the database, so SQL written by hand cannot skip
     * them. MySQL error 3819 (a CHECK) and a SIGNAL from a trigger have no mapping in Spring: they
     * come as an uncategorized exception, so the name of the constraint, or the text of the trigger,
     * in the message is what proves which rule rejected the row.
     */

    @Test
    void theDatabaseRejectsAMovementOfZeroCoins() {
        UUID account = newAccount();

        assertRejectedBy("chk_coins_ledgers_amount_sign",
                () -> rawInsert(account, "CHALLENGE_CREDIT", "0.00", "0.00", null));
    }

    @Test
    void theDatabaseRejectsACreditWithANegativeAmount() {
        UUID account = newAccount();

        assertRejectedBy("chk_coins_ledgers_amount_sign",
                () -> rawInsert(account, "CHALLENGE_CREDIT", "-5.00", "-5.00", null));
    }

    @Test
    void theDatabaseRejectsADebitWithAPositiveAmount() {
        UUID account = newAccount();

        assertRejectedBy("chk_coins_ledgers_amount_sign",
                () -> rawInsert(account, "DIRECT_PURCHASE_DEBIT", "5.00", "5.00", null));
    }

    @Test
    void theDatabaseRejectsAReversalWithoutItsOriginal() {
        UUID account = newAccount();

        // It carries its actor, so the only rule broken is the missing link to the original.
        assertRejectedBy("chk_coins_ledgers_reversion_link", () -> jdbcTemplate.update("INSERT INTO coins_ledgers "
                + "(id, account_id, amount, balance_after, movement_type, source_reference_id, "
                + "performed_by_actor_id, performed_by_actor_role, description, created_user, last_updated_user) "
                + "VALUES (?, ?, -5.00, -5.00, 'COINS_REVERSAL', 'raw', ?, 'ADMIN', 'x', 'u', 'u')",
                UUID.randomUUID().toString(), account.toString(), USER));
    }

    @Test
    void theDatabaseKeepsTheResultRevisionOnlyOnAnAdjustmentAndFromOne() {
        UUID account = newAccount();

        assertDoesNotThrow(() -> rawInsertWithRevision(account, "CHALLENGE_ADJUSTMENT_CREDIT", 1));
        assertDoesNotThrow(() -> rawInsertWithRevision(account, "CHALLENGE_ADJUSTMENT_CREDIT", null));
        assertRejectedBy("chk_coins_ledgers_result_revision",
                () -> rawInsertWithRevision(account, "CHALLENGE_CREDIT", 1));
        assertRejectedBy("chk_coins_ledgers_result_revision",
                () -> rawInsertWithRevision(account, "CHALLENGE_ADJUSTMENT_CREDIT", 0));
    }

    /**
     * chk_coins_ledgers_amount_sign is a hand copy of validateSign: every value of CoinMovementType,
     * in both signs, is accepted by the migrated schema exactly when the entity accepts it. A type
     * added to the ENUM but not to the CHECK fails here, not on every insert of that type.
     */
    @Test
    void theSignCheckAgreesWithTheEntityForEveryMovementType() {
        UUID account = newAccount();
        for (CoinMovementType movement : CoinMovementType.values()) {
            for (int signum : new int[] {1, -1}) {
                String label = movement + " with sign " + signum;
                if (CoinMovementSigns.entityAccepts(movement, signum)) {
                    UUID original = UUID.randomUUID();
                    rawSignedInsert(account, original, CoinMovementType.CHALLENGE_CREDIT, 1, null);
                    assertDoesNotThrow(() -> rawSignedInsert(account, UUID.randomUUID(), movement, signum,
                            original), label);
                } else {
                    assertRejectedBy("chk_coins_ledgers_amount_sign",
                            () -> rawSignedInsert(account, UUID.randomUUID(), movement, signum, null));
                }
            }
        }
    }

    private static void assertRejectedBy(String rule, Executable statement) {
        DataAccessException rejected = assertThrows(DataAccessException.class, statement);
        assertTrue(String.valueOf(rejected.getMessage()).contains(rule),
                "rejected by " + rule + ": " + rejected.getMessage());
    }

    @Test
    void theDatabaseRejectsAnOrdinaryMovementThatPointsAtAnotherEntry() {
        UUID account = newAccount();
        credit(account, "att-link", "10.00");
        UUID original = onlyEntryOf(account);

        assertRejectedBy("chk_coins_ledgers_reversion_link",
                () -> rawInsert(account, "CHALLENGE_ADJUSTMENT_CREDIT", "1.00", "11.00", original));
    }

    @Test
    void theDatabaseRejectsAReversalAcrossAccounts() {
        UUID mine = newAccount();
        UUID theirs = newAccount();
        credit(theirs, "att-theirs", "10.00");
        UUID theirEntry = onlyEntryOf(theirs);

        assertRejectedBy("a reversal must point at an entry of the same account", () -> jdbcTemplate.update(
                "INSERT INTO coins_ledgers "
                + "(id, account_id, amount, balance_after, movement_type, source_reference_id, reversion_of_id, "
                + "performed_by_actor_id, performed_by_actor_role, description, created_user, last_updated_user) "
                + "VALUES (?, ?, -10.00, -10.00, 'COINS_REVERSAL', 'att-theirs', ?, ?, 'ADMIN', 'x', 'u', 'u')",
                UUID.randomUUID().toString(), mine.toString(), theirEntry.toString(), USER));
    }

    @Test
    void theDatabaseRefusesToEditAnExistingLedgerEntry() {
        UUID account = newAccount();
        credit(account, "att-edit", "10.00");

        assertRejectedBy("UPDATE is not allowed", () -> jdbcTemplate.update(
                "UPDATE coins_ledgers SET amount = 999.00 WHERE account_id = ?", account.toString()));
        assertEquals(0, new BigDecimal("10.00").compareTo(persistedBalance(account)));
        assertConsistent(account);
    }

    @Test
    void theDatabaseRefusesToDeleteALedgerEntry() {
        UUID account = newAccount();
        credit(account, "att-delete", "10.00");

        assertRejectedBy("DELETE is not allowed", () -> jdbcTemplate.update(
                "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString()));
        assertEquals(1, ledgerRows(account));
    }

    @Test
    void onlyTheExactCleanupValueLetsADeleteThrough() {
        UUID account = newAccount();
        credit(account, "att-cleanup-value", "10.00");

        for (String value : List.of("0", "2", "-1", "NULL")) {
            DataAccessException rejected = assertThrows(DataAccessException.class,
                    () -> deleteWithCleanupValue(account, value), "cleanup variable = " + value);
            assertTrue(String.valueOf(rejected.getMessage()).contains("DELETE is not allowed"),
                    "cleanup variable = " + value + ": " + rejected.getMessage());
        }
        assertEquals(1, ledgerRows(account));
    }

    /** Sets the cleanup variable to that SQL value and deletes, on one connection, then resets it. */
    private void deleteWithCleanupValue(UUID account, String value) {
        jdbcTemplate.execute((ConnectionCallback<Integer>) connection -> {
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET " + LedgerCleanup.CLEANUP_VARIABLE + " = " + value);
                return statement.executeUpdate("DELETE FROM coins_ledgers WHERE account_id = '" + account + "'");
            } finally {
                try (Statement reset = connection.createStatement()) {
                    reset.execute("SET " + LedgerCleanup.CLEANUP_VARIABLE + " = NULL");
                }
            }
        });
    }

    @Test
    void theTestCleanupDeletesAndLeavesTheConnectionProtected() {
        UUID account = newAccount();
        credit(account, "att-cleanup", "10.00");

        LedgerCleanup.deleteAccountEntries(jdbcTemplate, "coins_ledgers", account.toString());

        assertEquals(0, ledgerRows(account));
        // The variable goes back to NULL on the same pooled connection: without that, the next
        // test that takes it would delete ledger rows without the trigger noticing.
        assertNull(jdbcTemplate.queryForObject("SELECT " + LedgerCleanup.CLEANUP_VARIABLE, Object.class));
    }

    @Test
    void theLivesLedgerIsAppendOnlyToo() {
        UUID account = newAccount();
        jdbcTemplate.update("INSERT INTO lives_ledgers "
                + "(id, account_id, quantity, lives_after, movement_type, source_reference_id, "
                + "created_user, last_updated_user) VALUES (?, ?, 3, 3, 'INITIAL_CREDIT', 'raw-insert', 'u', 'u')",
                UUID.randomUUID().toString(), account.toString());

        try {
            assertRejectedBy("UPDATE is not allowed", () -> jdbcTemplate.update(
                    "UPDATE lives_ledgers SET quantity = 9 WHERE account_id = ?", account.toString()));
            assertRejectedBy("DELETE is not allowed", () -> jdbcTemplate.update(
                    "DELETE FROM lives_ledgers WHERE account_id = ?", account.toString()));
        } finally {
            // The base cleanup only knows the coins ledger; without this the account cannot go.
            LedgerCleanup.deleteAccountEntries(jdbcTemplate, "lives_ledgers", account.toString());
        }
    }

    @Test
    void theDatabaseRejectsALivesReversalAcrossAccounts() {
        UUID mine = newAccount();
        UUID theirs = newAccount();
        String theirEntry = UUID.randomUUID().toString();
        jdbcTemplate.update("INSERT INTO lives_ledgers "
                + "(id, account_id, quantity, lives_after, movement_type, source_reference_id, "
                + "created_user, last_updated_user) VALUES (?, ?, 3, 3, 'INITIAL_CREDIT', 'raw-insert', 'u', 'u')",
                theirEntry, theirs.toString());
        try {
            assertRejectedBy("a reversal must point at an entry of the same account", () -> jdbcTemplate.update(
                    "INSERT INTO lives_ledgers "
                    + "(id, account_id, quantity, lives_after, movement_type, source_reference_id, reversion_of_id, "
                    + "performed_by_actor_id, performed_by_actor_role, description, created_user, last_updated_user) "
                    + "VALUES (?, ?, -3, 0, 'LIFE_REVERSAL', 'raw-insert', ?, ?, 'ADMIN', 'x', 'u', 'u')",
                    UUID.randomUUID().toString(), mine.toString(), theirEntry, USER));
        } finally {
            LedgerCleanup.deleteAccountEntries(jdbcTemplate, "lives_ledgers", theirs.toString());
        }
    }

    // ---- helpers ----

    private UUID newAccount() {
        return createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());
    }

    private CoinsLedgerEntryEntity credit(UUID account, String attempt, String amount) {
        return readCommitted().execute(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), account, attempt, new BigDecimal(amount)));
    }

    private CoinsLedgerEntryEntity adjust(UUID account, String attempt, String delta) {
        return readCommitted().execute(status ->
                adjustmentService.applyAdjustment(account, attempt, new BigDecimal(delta), 1));
    }

    private CoinsLedgerEntryEntity reverse(UUID entry, String reason) {
        return readCommitted().execute(status ->
                reversalService.reverseTransaction(entry, ADMIN, ActorRole.ADMIN, reason, null));
    }

    private void rawInsert(UUID account, String type, String amount, String balance, UUID reversionOf) {
        jdbcTemplate.update("INSERT INTO coins_ledgers "
                        + "(id, account_id, amount, balance_after, movement_type, source_reference_id, "
                        + "reversion_of_id, description, created_user, last_updated_user) "
                        + "VALUES (?, ?, ?, ?, ?, 'raw-insert', ?, 'raw', 'u', 'u')",
                UUID.randomUUID().toString(), account.toString(), new BigDecimal(amount),
                new BigDecimal(balance), type, reversionOf == null ? null : reversionOf.toString());
    }

    /**
     * Raw insert of one entry of that type and sign, with the fields its type requires (as
     * {@link CoinMovementSigns#entry} builds them): an actor on a manual grant and a reversal, and
     * the original only on a reversal.
     */
    private void rawSignedInsert(UUID account, UUID id, CoinMovementType movement, int signum, UUID original) {
        boolean reversal = movement == CoinMovementType.COINS_REVERSAL;
        boolean withActor = reversal || movement.isManualGrant();
        BigDecimal amount = BigDecimal.valueOf(signum).setScale(2);
        jdbcTemplate.update("INSERT INTO coins_ledgers "
                        + "(id, account_id, amount, balance_after, movement_type, source_reference_id, "
                        + "reversion_of_id, performed_by_actor_id, performed_by_actor_role, description, "
                        + "created_user, last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'u', 'u')",
                id.toString(), account.toString(), amount, amount, movement.name(), UUID.randomUUID().toString(),
                reversal ? original.toString() : null, withActor ? CoinMovementSigns.ACTOR.toString() : null,
                withActor ? CoinMovementSigns.ROLE.name() : null, withActor ? CoinMovementSigns.NOTE : null);
    }

    private void rawInsertWithRevision(UUID account, String type, Integer revision) {
        jdbcTemplate.update("INSERT INTO coins_ledgers "
                        + "(id, account_id, amount, balance_after, movement_type, source_reference_id, "
                        + "result_revision, created_user, last_updated_user) "
                        + "VALUES (?, ?, 1.00, 1.00, ?, 'raw-insert', ?, 'u', 'u')",
                UUID.randomUUID().toString(), account.toString(), type, revision);
    }

    private UUID onlyEntryOf(UUID account) {
        return UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NULL "
                        + "ORDER BY created_datetime, id LIMIT 1", String.class, account.toString()));
    }

    private UUID onlyCreditOf(UUID account) {
        return UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM coins_ledgers WHERE account_id = ? AND movement_type = 'CHALLENGE_CREDIT'",
                String.class, account.toString()));
    }

    private void assertNothingWritten(UUID account) {
        assertEquals(0, ledgerRows(account), "no ledger row may survive a rejected operation");
        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(account)), "the balance must not move");
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE aggregate_id = ?",
                Integer.class, account.toString()), "no event may be left in the outbox");
    }

    /** The persisted balance is the sum of the ledger and the reconciliation reports no difference. */
    private void assertConsistent(UUID account) {
        BigDecimal sum = jdbcTemplate.queryForObject(
                "SELECT COALESCE(SUM(amount), 0) FROM coins_ledgers WHERE account_id = ?", BigDecimal.class,
                account.toString());
        assertEquals(0, persistedBalance(account).compareTo(sum),
                "balance " + persistedBalance(account) + " differs from the ledger sum " + sum);
        AccountReconciliationResult result = reconciliation.reconcileAccount(account);
        assertTrue(result.isConsistent(), "reconciliation reports a difference of " + result.difference());
    }

    private CoinsLedgerEntryEntity reverseARandomEligibleEntry(UUID account, Random random) {
        List<String> eligible = jdbcTemplate.queryForList(
                "SELECT e.id FROM coins_ledgers e WHERE e.account_id = ? AND e.movement_type <> 'COINS_REVERSAL' "
                        + "AND NOT EXISTS (SELECT 1 FROM coins_ledgers r WHERE r.reversion_of_id = e.id) "
                        + "ORDER BY e.created_datetime, e.id",
                String.class, account.toString());
        if (eligible.isEmpty()) {
            return null;
        }
        return reverse(UUID.fromString(eligible.get(random.nextInt(eligible.size()))), "random reversal");
    }

    private void reverseTwice(UUID account, Random random) {
        List<String> reversed = jdbcTemplate.queryForList(
                "SELECT reversion_of_id FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL "
                        + "ORDER BY created_datetime, id",
                String.class, account.toString());
        if (!reversed.isEmpty()) {
            UUID entry = UUID.fromString(reversed.get(random.nextInt(reversed.size())));
            assertThrows(DuplicateReversalException.class, () -> reverse(entry, "again"));
        }
    }

    private void reverseAReversal(UUID account, Random random) {
        List<String> reversals = jdbcTemplate.queryForList(
                "SELECT id FROM coins_ledgers WHERE account_id = ? AND movement_type = 'COINS_REVERSAL' "
                        + "ORDER BY created_datetime, id",
                String.class, account.toString());
        if (!reversals.isEmpty()) {
            UUID entry = UUID.fromString(reversals.get(random.nextInt(reversals.size())));
            assertThrows(ReversalOfReversalNotAllowedException.class, () -> reverse(entry, "undo"));
        }
    }

    private static String money(Random random, int minCents, int maxCents) {
        int cents = minCents + random.nextInt(maxCents - minCents + 1);
        return BigDecimal.valueOf(cents, 2).toPlainString();
    }

    /** Runs the tasks at the same moment; each outcome is null on success or the exception it threw. */
    private List<Object> runConcurrently(int count, java.util.function.IntFunction<Runnable> tasks)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(count, TestOrganizations.TEST_ORGANIZATION_THREADS);
        CountDownLatch ready = new CountDownLatch(count);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Object>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < count; index++) {
                Runnable task = tasks.apply(index);
                Callable<Object> call = () -> {
                    ready.countDown();
                    go.await();
                    try {
                        task.run();
                        return null;
                    } catch (RuntimeException failure) {
                        return failure;
                    }
                };
                futures.add(pool.submit(call));
            }
            assertTrue(ready.await(TIMEOUT_SECONDS, TimeUnit.SECONDS), "the workers did not start");
            go.countDown();
            List<Object> outcomes = new ArrayList<>();
            for (Future<Object> future : futures) {
                outcomes.add(future.get(TIMEOUT_SECONDS, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }
}
