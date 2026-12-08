package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemTransitionEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemTransitionType;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemTransitionRepository;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.util.AopTestUtils;
import org.springframework.transaction.IllegalTransactionStateException;

/**
 * The registry of item transitions against the real database: what a
 * challenge does to an item leaves one row, written in the transaction of the
 * change, so it never outlives a closure that was rolled back.
 */
class InventoryItemTransitionsMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    /** Spied so a test can make a ledger row fail and see the item change roll back with it. */
    @MockitoSpyBean
    private InventoryItemTransitionRepository registry;

    @Autowired
    private InventoryItemRepository items;

    @Test
    void aCompletedAttemptRecordsTheReservationAndTheSpentLastCharge() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RESOLVED|RESERVED|CONSUMED|true|0"), transitions(item, attempt));
        assertEquals(2, auditRows(item));
    }

    @Test
    void aChargeThatLeavesMoreIsRecordedAsSpentAndBackInItsRow() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|2",
                "RESOLVED|RESERVED|EQUIPPED|true|1"), transitions(item, attempt));
    }

    @Test
    void anItemTheAttemptDoesNotListIsResolvedWithoutSpendingACharge() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", null));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RESOLVED|RESERVED|EQUIPPED|false|1"), transitions(item, attempt));
    }

    @Test
    void anAbortRecordsTheReleaseWithoutSpendingACharge() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RELEASED|RESERVED|EQUIPPED|false|1"), transitions(item, attempt));
    }

    @Test
    void aRetriedReservationOfTheSameAttemptDoesNotRecordItAgain() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        reserve(account, attempt);

        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(item, attempt));
    }

    @Test
    void aRejectedClosureRollsBackItsRowsAndKeepsOnlyTheReservation() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "-5", item));

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(item, attempt));
    }

    @Test
    void oneItemSpentInTwoAttemptsLeavesTheRowsOfBothWithTheChargesThatWereLeft() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attemptA = UUID.randomUUID().toString();
        reserve(account, attemptA).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attemptA, "APPROVED", "10.00", item));
        equipAgain(account, item);
        String attemptB = UUID.randomUUID().toString();
        reserve(account, attemptB).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attemptB, "APPROVED", "10.00", item));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|2",
                "RESOLVED|RESERVED|EQUIPPED|true|1"), transitions(item, attemptA));
        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RESOLVED|RESERVED|CONSUMED|true|0"), transitions(item, attemptB));
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions"
                + " WHERE item_id = ? AND charge_spent = 1", Integer.class, item.toString()));
        assertReconciled(item);
    }

    @Test
    void aReservationRecordsEveryItemItTakesAndTheClosureRecordsEachOneWithItsOwnResult() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID boost = buyAndEquipItem(account);
        UUID shield = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(boost, attempt));
        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(shield, attempt));

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", boost));

        assertEquals("RESOLVED|RESERVED|CONSUMED|true|0", transitions(boost, attempt).get(1));
        assertEquals("RESOLVED|RESERVED|EQUIPPED|false|1", transitions(shield, attempt).get(1));
    }

    @Test
    void aShieldKeptByAnApprovedAttemptIsRecordedWithoutSpendingACharge() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", shield));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RESOLVED|RESERVED|EQUIPPED|false|1"), transitions(shield, attempt));
    }

    @Test
    void aShieldThatAbsorbsAFailureIsRecordedAsSpentAndConsumed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "DISAPPROVE", "0", shield));

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|1",
                "RESOLVED|RESERVED|CONSUMED|true|0"), transitions(shield, attempt));
    }

    @Test
    void theSameAttemptInAnotherAccountKeepsItsRowsApart() throws Exception {
        String attempt = UUID.randomUUID().toString();
        Fixture closed = account(INITIAL_LIVES);
        UUID itemOfClosed = buyAndEquipItem(closed);
        reserve(closed, attempt).andExpect(status().isCreated());
        Fixture other = account(INITIAL_LIVES);
        UUID itemOfOther = buyAndEquipItem(other);
        reserve(other, attempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, closed,
                completed(closed, attempt, "APPROVED", "10.00", itemOfClosed));

        assertEquals(2, transitions(itemOfClosed, attempt).size());
        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(itemOfOther, attempt));
        assertEquals("RESERVED", itemStatus(itemOfOther));
    }

    @Test
    void aSecondClosureOfTheSameAttemptIsRejectedAndAddsNoRows() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String firstEvent = UUID.randomUUID().toString();
        String payload = completed(account, attempt, "APPROVED", "10.00", item);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, firstEvent);
        List<String> afterTheFirst = transitions(item, attempt);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, firstEvent);
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload);

        assertEquals(afterTheFirst, transitions(item, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertEquals(1, remainingUses(item));
    }

    @Test
    void anAbortAfterTheClosureIsRejectedAndRecordsNoRelease() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));
        List<String> afterTheClosure = transitions(item, attempt);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals(afterTheClosure, transitions(item, attempt));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
    }

    @Test
    void anAbortRejectedBecauseTheAccountIsInactiveRollsBackTheReleaseRow() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        deactivate(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(List.of("RESERVED|EQUIPPED|RESERVED|false|1"), transitions(item, attempt));
    }

    @Test
    void anAttemptThatReservedNothingRecordsNothingWhenItIsAbortedOrClosed() throws Exception {
        Fixture aborted = account(INITIAL_LIVES);
        String abortedAttempt = UUID.randomUUID().toString();
        reserve(aborted, abortedAttempt).andExpect(status().isCreated());
        Fixture closed = account(INITIAL_LIVES);
        String closedAttempt = UUID.randomUUID().toString();
        reserve(closed, closedAttempt).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, aborted, aborted(aborted, abortedAttempt));
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, closed,
                completed(closed, closedAttempt, "APPROVED", "10.00", null));

        assertEquals(0, rowsOf(aborted));
        assertEquals(0, rowsOf(closed));
    }

    @Test
    void anItemEquippedButNotReservedByTheAttemptIsNotRecorded() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        UUID lateItem = buyAndEquipItem(account);

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", lateItem));

        assertEquals(0, rowsOf(account));
        assertEquals("EQUIPPED", itemStatus(lateItem));
    }

    @Test
    void twoClosuresOfTheSameAttemptAtTheSameTimeRecordTheResolutionOnce() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        String payload = completed(account, attempt, "APPROVED", "10.00", item);
        String firstEvent = trackEvent(UUID.randomUUID().toString());
        String secondEvent = trackEvent(UUID.randomUUID().toString());

        CountDownLatch go = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            List<Future<?>> closures = List.of(
                    pool.submit(() -> closeWhenReleased(go, account, payload, firstEvent)),
                    pool.submit(() -> closeWhenReleased(go, account, payload, secondEvent)));
            go.countDown();
            for (Future<?> closure : closures) {
                closure.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(List.of(
                "RESERVED|EQUIPPED|RESERVED|false|2",
                "RESOLVED|RESERVED|EQUIPPED|true|1"), transitions(item, attempt));
        assertEquals(1, remainingUses(item));
        Map<String, Integer> published = outboxEventTypes(account);
        assertEquals(1, published.getOrDefault("LIQUIDATION_APPLIED", 0));
        assertEquals(1, published.getOrDefault("LIQUIDATION_REJECTED", 0));
        assertEquals("ATTEMPT_ALREADY_SETTLED", rejectionReason(account, attempt));
        assertReconciled(item);
    }

    @Test
    void theQueriesOfTheReferenceDocumentRunAndFindWhatTheyPromise() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        String closed = UUID.randomUUID().toString();
        reserve(account, closed).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, closed, "APPROVED", "10.00", item));
        equipAgain(account, item);
        String open = UUID.randomUUID().toString();
        reserve(account, open).andExpect(status().isCreated());

        List<String> queries = queriesOfTheReferenceDocument();
        assertEquals(4, queries.size(), "the document should have four example queries");
        String[] values = {account.id().toString(), closed, item.toString()};

        // 1. charges spent by an attempt, per item
        List<Map<String, Object>> spent = run(queries.get(0), values);
        assertEquals(1, spent.size());
        assertEquals(item.toString(), spent.get(0).get("item_id"));
        assertEquals(1, ((Number) spent.get(0).get("cargas_gastadas")).intValue());
        // 2. the whole history of an item, in order
        List<Map<String, Object>> history = run(queries.get(1), values);
        assertEquals(4, history.size());
        assertEquals("ACQUIRED", history.get(0).get("transition_type"));
        assertEquals("RESERVED", history.get(1).get("transition_type"));
        assertEquals("RESOLVED", history.get(2).get("transition_type"));
        assertEquals(open, history.get(3).get("challenge_id"));
        // 3. reserved and never closed: only the open attempt of this item (other rows may belong to other tests)
        List<Map<String, Object>> stillOpen = run(queries.get(2), values).stream()
                .filter(row -> item.toString().equals(row.get("item_id"))).toList();
        assertEquals(1, stillOpen.size());
        assertEquals(open, stillOpen.get(0).get("challenge_id"));
        // 4. reconciliation: nothing for this item
        assertTrue(run(queries.get(3), values).stream()
                .noneMatch(row -> item.toString().equals(row.get("id"))));
    }

    @Test
    void theRegistryRefusesToWriteOutsideATransaction() {
        InventoryItemEntity item = InventoryItemEntity.create(UUID.randomUUID(), "system",
                new ItemSnapshot("cat-1", "Item", "TYPE", "EFFECT", ApplicableChallengeScope.ALL, "ord-1", 2, null, null, null, null, true));
        item.equip(EquipmentRow.PRACTICAL);
        item.reserve("attempt-1");
        InventoryItemTransitionEntity row = InventoryItemTransitionEntity.of(UUID.randomUUID(), item,
                "attempt-1", ItemTransitionType.RESERVED, false);

        assertThrows(IllegalTransactionStateException.class, () -> registry.registerIfAbsent(row));
    }

    /** Waits for the signal and then delivers the closure, so two of them reach the database together. */
    private void closeWhenReleased(CountDownLatch go, Fixture account, String payload, String eventId) {
        try {
            go.await();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        }
        deliver(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account, payload, eventId);
    }

    /**
     * The charges the item says it spent have to be the ones the registry adds up (a closure or a
     * rectification to disapproved), minus the ones that a reversal (CHARGE_RESTORED) or a rectification
     * to approved (RECTIFICATION_RESTORED) gave back.
     */
    private void assertReconciled(UUID item) {
        assertEquals(0, jdbcTemplate.queryForObject("""
                SELECT COUNT(*) FROM (
                    SELECT i.id, (i.max_charges - i.remaining_uses) AS in_item,
                           COALESCE(SUM(CASE WHEN t.charge_spent = 1 THEN 1
                                             WHEN t.transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
                                                  THEN -1
                                             ELSE 0 END), 0) AS in_registry
                    FROM inventory_items i
                    LEFT JOIN inventory_item_transitions t ON t.item_id = i.id
                    WHERE i.id = ?
                    GROUP BY i.id, i.max_charges, i.remaining_uses
                    HAVING in_item <> in_registry) mismatches
                """, Integer.class, item.toString()), "the registry does not add up to the charges of the item");
    }

    /** The example queries of docs/app_doc/inventory-reference.md, in order, without their comments. */
    private static List<String> queriesOfTheReferenceDocument() throws Exception {
        String doc = Files.readString(Path.of("docs/app_doc/inventory-reference.md")).replace("\r\n", "\n");
        Matcher block = Pattern.compile("```sql\n(.*?)```", Pattern.DOTALL).matcher(doc);
        List<String> queries = new ArrayList<>();
        while (block.find()) {
            for (String statement : block.group(1).split(";\\s*\\n")) {
                String sql = statement.lines().filter(line -> !line.trim().startsWith("--"))
                        .reduce("", (a, b) -> a + b + "\n").trim().replace(";", "");
                if (!sql.isEmpty()) {
                    queries.add(sql);
                }
            }
        }
        return queries;
    }

    /** Runs a query of the document replacing :cuenta, :intento and :item by the given values. */
    private List<Map<String, Object>> run(String query, String[] values) {
        String sql = query.replace(":cuenta", "'" + values[0] + "'")
                .replace(":intento", "'" + values[1] + "'")
                .replace(":item", "'" + values[2] + "'");
        return jdbcTemplate.queryForList(sql);
    }

    @Test
    void aPurchaseRecordsTheAcquisitionWithoutAChallenge() {
        Fixture account = account(INITIAL_LIVES);

        UUID item = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);

        assertEquals(List.of("ACQUIRED|-|AVAILABLE|false|2"), ledgerRowsWithoutChallenge(item));
    }

    @Test
    void aRevocationRecordsTheStatusTheItemHadBefore() {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String eventId = UUID.randomUUID().toString();
        String order = jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?",
                String.class, item.toString());

        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(eventId, order, account.student(), account.course()), eventId);

        assertEquals("REVOKED", itemStatus(item));
        assertEquals(List.of("ACQUIRED|-|AVAILABLE|false|1", "REVOKED|EQUIPPED|REVOKED|false|1"),
                ledgerRowsWithoutChallenge(item));
    }

    @Test
    void onlyThePurchaseAndTheRevocationGoWithoutAChallenge() {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();

        // Each row is valid for the CHECK of statuses: only the CHECK of the challenge refuses it.
        assertThrows(DataAccessException.class,
                () -> insertRow(account, item, attempt, "ACQUIRED", null, "AVAILABLE"));
        assertThrows(DataAccessException.class,
                () -> insertRow(account, item, attempt, "REVOKED", "EQUIPPED", "REVOKED"));
        assertThrows(DataAccessException.class,
                () -> insertRow(account, item, null, "RESERVED", "EQUIPPED", "RESERVED"));
        assertThrows(DataAccessException.class,
                () -> insertRow(account, item, null, "RESOLVED", "RESERVED", "AVAILABLE"));
        assertEquals(1, insertRow(account, item, attempt, "RESERVED", "EQUIPPED", "RESERVED"));
    }

    @Test
    void aPurchaseWhoseLedgerRowFailsLeavesNoItem() {
        Fixture account = account(INITIAL_LIVES);
        String order = UUID.randomUUID().toString();
        doThrow(new IllegalStateException("ledger down")).when(spiedRegistry())
                .registerIfAbsent(argThat(row -> row != null && row.getTransitionType() == ItemTransitionType.ACQUIRED));

        assertThrows(RuntimeException.class, () -> dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, """
                {"student_id": "%s", "course_id": "%s", "order_id": "%s", "catalog_item_id": "%s",
                 "item_name": "Item", "item_type": "%s", "effect": "%s", "applicable_challenge_scope": "ALL", "usable_in_exams": true, "max_charges": 1, "multiplier": 1.50}
                """.formatted(account.student(), account.course(), order, SINGLE_CHARGE_ITEM,
                InventoryItemFixtures.BOOST_COINS, InventoryItemFixtures.BOOST_COINS_EFFECT)));

        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items WHERE order_id = ?",
                Integer.class, order));
    }

    @Test
    void aRevocationWhoseLedgerRowFailsLeavesTheItemAsItWas() {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String eventId = UUID.randomUUID().toString();
        String order = jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?",
                String.class, item.toString());
        doThrow(new IllegalStateException("ledger down")).when(spiedRegistry())
                .registerIfAbsent(argThat(row -> row != null && row.getTransitionType() == ItemTransitionType.REVOKED));

        assertThrows(RuntimeException.class, () -> dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET,
                account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(eventId, order, account.student(), account.course()), eventId));

        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals(List.of("ACQUIRED|-|AVAILABLE|false|1"), ledgerRowsWithoutChallenge(item));
    }

    @Test
    void theBackfillGivesEveryOldItemItsAcquisition() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID consumed = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", consumed));
        UUID equipped = buyAndEquipItem(account, TWO_CHARGE_ITEM, InventoryItemFixtures.BOOST_COINS,
                InventoryItemFixtures.BOOST_COINS_EFFECT);
        List<UUID> old = List.of(consumed, equipped);
        // Items from before the migration have no row outside a challenge.
        jdbcTemplate.update("DELETE FROM inventory_item_transitions WHERE account_id = ? AND challenge_id IS NULL",
                account.id().toString());

        jdbcTemplate.update(backfillOfTheMigration() + " WHERE i.account_id = ?", account.id().toString());

        assertEquals("CONSUMED", itemStatus(consumed));
        assertEquals(List.of("ACQUIRED|-|AVAILABLE|false|1"), ledgerRowsWithoutChallenge(consumed));
        assertEquals(List.of("ACQUIRED|-|AVAILABLE|false|2"), ledgerRowsWithoutChallenge(equipped));
        for (UUID item : old) {
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM inventory_item_transitions t JOIN inventory_items i ON i.id = t.item_id
                    WHERE t.item_id = ? AND t.transition_type = 'ACQUIRED' AND t.created_datetime = i.created_datetime
                      AND t.created_user = ?
                    """, Integer.class, item.toString(), SystemActor.SYSTEM_USER_ID));
            // The original purchase row and the backfilled one: the trigger copies every insert.
            assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions_audit"
                    + " WHERE item_id = ? AND transition_type = 'ACQUIRED'", Integer.class, item.toString()));
        }
    }

    /** The spy behind the transactional proxy: stubbing through the proxy would need a transaction. */
    private InventoryItemTransitionRepository spiedRegistry() {
        return AopTestUtils.getUltimateTargetObject(registry);
    }

    /** The backfill statement of V20261027120000, without its final semicolon. */
    private static String backfillOfTheMigration() throws Exception {
        String sql = Files.readString(Path.of(
                "src/main/resources/db/migration/V20261027120000__inventory_item_transitions_acquired_revoked.sql"))
                .replace("\r\n", "\n");
        int start = sql.indexOf("INSERT INTO inventory_item_transitions");
        return sql.substring(start, sql.indexOf(';', start));
    }

    private int insertRow(Fixture account, UUID item, String challenge, String type, String from, String to) {
        return jdbcTemplate.update("""
                INSERT INTO inventory_item_transitions (id, account_id, item_id, challenge_id, transition_type,
                    from_status, to_status, charge_spent, remaining_uses_after, created_user, last_updated_user)
                VALUES (?, ?, ?, ?, ?, ?, ?, 0, 1, ?, ?)
                """, UUID.randomUUID().toString(), account.id().toString(), item.toString(), challenge, type, from,
                to, SystemActor.SYSTEM_USER_ID, SystemActor.SYSTEM_USER_ID);
    }

    @Test
    void theMovementHistoryShowsWhatTheStudentSeesNewestFirst() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "10.00", item));

        List<ItemMovementEntryResponse> page = items.findMovements(account.id(), null, null, 0, 20);

        // RESERVED is left out: only the purchase and the spent charge are movements for the student.
        assertEquals(List.of(ItemTransitionType.RESOLVED, ItemTransitionType.ACQUIRED),
                page.stream().map(ItemMovementEntryResponse::movementType).toList());
        assertEquals(2, items.countMovements(account.id(), null, null));
        ItemMovementEntryResponse spent = page.get(0);
        assertEquals(item, spent.itemInstanceId());
        assertEquals(attempt, spent.challengeId());
        assertEquals(0, spent.remainingUsesAfter());
        assertEquals(1, spent.maxCharges());
        assertNull(page.get(1).challengeId());
        assertEquals(1, items.findMovements(account.id(), null, null, 1, 1).size());
        Instant tomorrow = Instant.now().plus(1, ChronoUnit.DAYS);
        assertEquals(0, items.countMovements(account.id(), tomorrow, null));
        assertEquals(2, items.countMovements(account.id(), null, tomorrow));
    }

    /** Rows of the item outside any challenge as type|from|to|chargeSpent|remainingUses, in writing order. */
    private List<String> ledgerRowsWithoutChallenge(UUID item) {
        return jdbcTemplate.queryForList("""
                SELECT CONCAT(transition_type, '|', COALESCE(from_status, '-'), '|', to_status, '|',
                       IF(charge_spent = 1, 'true', 'false'), '|', remaining_uses_after)
                FROM inventory_item_transitions
                WHERE item_id = ? AND challenge_id IS NULL
                ORDER BY created_datetime, FIELD(transition_type, 'ACQUIRED', 'REVOKED')
                """, String.class, item.toString());
    }

    /** Equips an item again after a challenge gave it back, as Roadmap's command does. */
    private void equipAgain(Fixture account, UUID item) {
        dispatch(ACCOUNTING_EVENTS, "ITEM_EQUIP_REQUESTED", ROADMAP, account, """
                {"student_id": "%s", "course_id": "%s", "item_instance_ids": ["%s"], "row": "PRACTICAL"}
                """.formatted(account.student(), account.course(), item));
        assertEquals("EQUIPPED", itemStatus(item));
    }

    /** Rows a challenge wrote for the account; the purchase of its items has none. */
    private int rowsOf(Fixture account) {
        return jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_item_transitions WHERE account_id = ?"
                + " AND challenge_id IS NOT NULL", Integer.class, account.id().toString());
    }

    /** Rows of the item for the attempt as type|from|to|chargeSpent|remainingUses, in writing order. */
    private List<String> transitions(UUID item, String attempt) {
        return jdbcTemplate.queryForList("""
                SELECT CONCAT(transition_type, '|', from_status, '|', to_status, '|',
                       IF(charge_spent = 1, 'true', 'false'), '|', remaining_uses_after)
                FROM inventory_item_transitions
                WHERE item_id = ? AND challenge_id = ?
                ORDER BY created_datetime, FIELD(transition_type, 'RESERVED', 'RESOLVED', 'RELEASED')
                """, String.class, item.toString(), attempt);
    }

    private int auditRows(UUID item) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM inventory_item_transitions_audit WHERE item_id = ? AND challenge_id IS NOT NULL",
                Integer.class, item.toString());
    }
}
