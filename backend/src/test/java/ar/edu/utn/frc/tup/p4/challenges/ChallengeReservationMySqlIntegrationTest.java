package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReservationResponse;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.ItemNotAvailableException;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeReservationService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemTransactionService;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

/**
 * The reservation orchestrator against real MySQL 8, with life holds and the
 * real inventory writer on. Proves the "all or nothing" of the model (4.b.b.b):
 * when the items fail after createLifeHold already wrote, the hold, the
 * reservedLives of the account and the items roll back together.
 * It also proves the two races of Bruno's review: two simultaneous requests of
 * the same account, where the first one stops inside its transaction (account
 * locked, item already RESERVED) until the second one is waiting.
 * The MySQL container is shared: each test deletes the rows it created.
 */
@TestPropertySource(properties = {
        "app.lifeholds.enabled=true",
        "app.lives.writer.enabled=true",
        "app.inventory.writer.enabled=true",
        "app.challenges.reservations.enabled=true"
})
class ChallengeReservationMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String PRACTICAL = "PRACTICAL";
    private static final String SHIELD_EFFECT = "ABSORB_FAILURE";
    private static final String XP_BOOST_EFFECT = "BOOST_XP";
    private static final String COINS_BOOST_EFFECT = "BOOST_COINS";
    private static final Instant T0 = Instant.parse("2026-10-01T10:00:00Z");
    private static final long WAIT_SECONDS = 20;
    /** Pause between two looks at performance_schema while the second request reaches the lock. */
    private static final long LOCK_WAIT_POLL_MILLIS = 20;

    @Autowired
    private ChallengeReservationService service;

    @MockitoSpyBean
    private InventoryItemService inventory;

    @Autowired
    private InventoryItemTransactionService equipment;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private PlatformTransactionManager transactions;

    private final List<UUID> createdAccounts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes holds, items nor accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_type = 'LIFE_HOLD' AND aggregate_id IN"
                    + " (SELECT id FROM life_holds WHERE account_id = ?)", account.toString());
            jdbc.update("DELETE FROM life_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM inventory_item_transitions WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM inventory_items WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
    }

    @Test
    void reservesTheLifeAndTheEquippedItemInTheSameCommit() {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), "ALL");
        String challenge = UUID.randomUUID().toString();

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                response.lifeHoldId()));
        assertEquals(1, reservedLives(account.id()));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals(challenge, jdbc.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, item.toString()));
    }

    @Test
    void anItemFailureAfterTheHoldRollsBackTheHoldTheReservedLifeAndTheItems() {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), "ALL");
        // Reserves for real and then fails, as if a second item had been unequipped in between:
        // the first item already moved to RESERVED inside the transaction when the error comes.
        doAnswer(invocation -> {
            invocation.callRealMethod();
            throw new ItemNotAvailableException(List.of(UUID.randomUUID()));
        }).when(inventory).reserveItemsForChallenge(any(), any(), any());

        assertThrows(ItemNotAvailableException.class, () -> service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true, ItemSelectionFilter.none(), false));

        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?", Integer.class,
                account.id().toString()));
        assertEquals(0, reservedLives(account.id()));
        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(jdbc.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?",
                String.class, item.toString()));
    }

    @Test
    void twoSimultaneousRequestsForTheSameChallengeGetTheSameReservation() throws Exception {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), "ALL");
        String challenge = UUID.randomUUID().toString();

        List<ChallengeReservationResponse> responses = raceTwo(account, challenge, challenge);

        assertEquals(responses.get(0).lifeHoldId(), responses.get(1).lifeHoldId());
        assertEquals(responses.get(0).reservedItems(), responses.get(1).reservedItems());
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM life_holds WHERE account_id = ?", Integer.class,
                account.id().toString()));
        assertEquals(1, reservedLives(account.id()));
        assertEquals("RESERVED", itemStatus(item));
    }

    @Test
    void aSimultaneousAttemptForAnotherChallengeReservesItsLifeWithoutTheItemTheFirstOneTook() throws Exception {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), "ALL");
        String firstChallenge = UUID.randomUUID().toString();
        String secondChallenge = UUID.randomUUID().toString();

        List<ChallengeReservationResponse> responses = raceTwo(account, firstChallenge, secondChallenge);

        assertEquals(1, responses.get(0).reservedItems().size());
        assertTrue(responses.get(1).reservedItems().isEmpty());
        assertEquals(2, reservedLives(account.id()));
        assertEquals(firstChallenge, jdbc.queryForObject(
                "SELECT reserved_challenge_id FROM inventory_items WHERE id = ?", String.class, item.toString()));
    }

    // ---- item filter (issue #188, G09-HU43): the six cases Motor asked for ---------------------

    @Test
    void itemsNotAllowedReservesNoItemButTheLifeHoldIsStillCreated() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(false, null, null), false);

        assertTrue(response.reservedItems().isEmpty());
        assertEquals(1, reservedLives(account.id()));
        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                response.lifeHoldId()));
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    @Test
    void onlyTheShieldIsReservedWhenOnlyItsEffectIsAllowed() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID boost = equippedItem(account.id(), COINS_BOOST_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, List.of(SHIELD_EFFECT), null), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(shield, response.reservedItems().get(0).itemInstanceId());
        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
    }

    @Test
    void withSeveralEligibleItemsAMaximumOfOneKeepsTheOldestOneAndLeavesTheRestEquipped() {
        Fixture account = account(3);
        UUID newest = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(20), 1);
        UUID oldest = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID middle = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(10), 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, false,
                new ItemSelectionFilter(true, null, 1), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(oldest, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(newest));
        assertEquals("EQUIPPED", itemStatus(middle));
    }

    @Test
    void onTheSameInstantTheInstanceWithFewerChargesLeftIsTheOneKept() {
        Fixture account = account(3);
        UUID moreCharges = equippedItem(account.id(), SHIELD_EFFECT, T0, 3);
        UUID fewerCharges = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, false,
                new ItemSelectionFilter(true, null, 1), false);

        assertEquals(fewerCharges, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(moreCharges));
    }

    @Test
    void aMaximumOfZeroReservesNothing() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, null, 0), false);

        assertTrue(response.reservedItems().isEmpty());
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, reservedLives(account.id()));
    }

    @Test
    void resendingTheSameAttemptReturnsTheSameInstancesWhateverTheNewFilterSays() {
        Fixture account = account(3);
        UUID oldest = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID newer = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(10), 1);
        String challenge = UUID.randomUUID().toString();
        ChallengeReservationResponse first = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, new ItemSelectionFilter(true, null, 1), false);

        ChallengeReservationResponse retry = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, new ItemSelectionFilter(false, null, 0), false);

        assertEquals(first.lifeHoldId(), retry.lifeHoldId());
        assertEquals(first.reservedItems(), retry.reservedItems());
        assertEquals(oldest, retry.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(newer));
        assertEquals(1, reservedLives(account.id()));
    }

    @Test
    void resendingAnAttemptWithoutALifeAtStakeReturnsTheSameInstancesAndReservesNothingElse() {
        Fixture account = account(3);
        UUID oldest = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID newer = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(10), 1);
        String challenge = UUID.randomUUID().toString();
        service.createChallengeReservation(account.student(), account.course(), challenge, PRACTICAL, false,
                new ItemSelectionFilter(true, null, 1), false);

        ChallengeReservationResponse retry = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, false, ItemSelectionFilter.none(), false);

        assertEquals(1, retry.reservedItems().size());
        assertEquals(oldest, retry.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(newer));
    }

    @Test
    void withoutAFilterEveryApplicableItemIsReservedAsBefore() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID boost = equippedItem(account.id(), COINS_BOOST_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals(2, response.reservedItems().size());
        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    // ---- one item per effect (team decision 2026-10-18) -------------------------------------

    @Test
    void twoEquippedItemsOfTheSameEffectReserveTheOldestAndLeaveTheOtherEquipped() {
        Fixture account = account(3);
        UUID newer = equippedItem(account.id(), XP_BOOST_EFFECT, T0.plusSeconds(10), 1);
        UUID oldest = equippedItem(account.id(), XP_BOOST_EFFECT, T0, 1);
        UUID coins = equippedItem(account.id(), COINS_BOOST_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals(2, response.reservedItems().size());
        assertEquals("RESERVED", itemStatus(oldest));
        assertEquals("RESERVED", itemStatus(coins));
        assertEquals("EQUIPPED", itemStatus(newer));
    }

    @Test
    void aMaximumOfOneCountsEffectsSoTheDuplicateDoesNotDisplaceAnotherEffect() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID duplicate = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(1), 1);
        UUID xp = equippedItem(account.id(), XP_BOOST_EFFECT, T0.plusSeconds(2), 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, null, 1), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(shield, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(duplicate));
        assertEquals("EQUIPPED", itemStatus(xp));
    }

    @Test
    void aRetryReturnsTheSameItemAndDoesNotChooseAmongTheDuplicatesAgain() {
        Fixture account = account(3);
        String challenge = UUID.randomUUID().toString();
        UUID oldest = equippedItem(account.id(), XP_BOOST_EFFECT, T0, 1);
        UUID duplicate = equippedItem(account.id(), XP_BOOST_EFFECT, T0.plusSeconds(10), 1);

        ChallengeReservationResponse first = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, ItemSelectionFilter.none(), false);
        ChallengeReservationResponse retry = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals(1, first.reservedItems().size());
        assertEquals(1, retry.reservedItems().size());
        assertEquals(oldest, retry.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(duplicate));
    }

    // ---- effect codes as Mercado emits them (ItemConfirmedPayloadDto.effectCodeFor) -----------

    @Test
    void allowingAbsorbFailureReservesTheShieldAndLeavesTheXpBoostEquipped() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID xpBoost = equippedItem(account.id(), XP_BOOST_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, List.of(SHIELD_EFFECT), null), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(shield, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(xpBoost));
    }

    @Test
    void allowingBoostXpReservesTheXpBoostAndLeavesTheShieldEquipped() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID xpBoost = equippedItem(account.id(), XP_BOOST_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, List.of(XP_BOOST_EFFECT), null), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(xpBoost, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    /**
     * Known limit: effects are compared as exact text with the stored item_effect.
     * Accounting does not read the front alias SHIELD, so the shield is not
     * reserved. Motor translates it to ABSORB_FAILURE before reserving (its PR
     * #319, tpi-engine-challenge#313), so the alias should never arrive. If this
     * test starts failing, the limit was lifted and the model must say so.
     */
    @Test
    void knownLimitAllowingTheShieldAliasDoesNotReserveTheShield() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true,
                new ItemSelectionFilter(true, List.of("SHIELD"), null), false);

        assertTrue(response.reservedItems().isEmpty());
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    @Test
    void aRetryThatTurnsOnTheLifeAtStakeCreatesTheHoldAndReservesNoMoreItems() {
        Fixture account = account(3);
        UUID oldest = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        UUID newer = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(10), 1);
        String challenge = UUID.randomUUID().toString();
        ChallengeReservationResponse first = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, false, new ItemSelectionFilter(true, null, 1), false);
        assertNull(first.lifeHoldId());
        assertEquals(0, reservedLives(account.id()));

        ChallengeReservationResponse retry = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals("PENDING", jdbc.queryForObject("SELECT status FROM life_holds WHERE id = ?", String.class,
                retry.lifeHoldId()));
        assertEquals(first.reservedItems(), retry.reservedItems());
        assertEquals(oldest, retry.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(newer));
        assertEquals(1, reservedLives(account.id()));
    }

    /**
     * Known limit (risk R5 of the model): with no hold and nothing reserved the second request
     * cannot tell it is a retry, so it applies its own filter. This test documents it; if it
     * starts failing, the limit was lifted and the model must say so.
     */
    @Test
    void knownLimitARetryWithoutHoldAfterAnEmptyFirstRequestAppliesTheNewFilter() {
        Fixture account = account(3);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        String challenge = UUID.randomUUID().toString();
        ChallengeReservationResponse first = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, false, new ItemSelectionFilter(false, null, null), false);
        assertTrue(first.reservedItems().isEmpty());

        ChallengeReservationResponse retry = service.createChallengeReservation(account.student(),
                account.course(), challenge, PRACTICAL, false, ItemSelectionFilter.none(), false);

        assertEquals(1, retry.reservedItems().size());
        assertEquals(shield, retry.reservedItems().get(0).itemInstanceId());
    }

    // ---- what the reservation leaves out, and what happens to the equipment ----------------------

    @Test
    void aBoostWithoutAFactorIsLeftOutOfTheReservation() {
        Fixture account = account(3);
        UUID old = boostWithoutFactor(account.id(), COINS_BOOST_EFFECT, T0);
        UUID shield = equippedItem(account.id(), SHIELD_EFFECT, T0.plusSeconds(1), 1);

        ChallengeReservationResponse response = service.createChallengeReservation(account.student(),
                account.course(), UUID.randomUUID().toString(), PRACTICAL, true, ItemSelectionFilter.none(), false);

        assertEquals(1, response.reservedItems().size());
        assertEquals(shield, response.reservedItems().get(0).itemInstanceId());
        assertEquals("EQUIPPED", itemStatus(old));
    }

    @Test
    void aSelectionThatOmitsAReservedItemKeepsItsRowAndItGoesBackToEquippedWhenReleased() {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        String challenge = UUID.randomUUID().toString();
        service.createChallengeReservation(account.student(), account.course(), challenge, PRACTICAL, false,
                ItemSelectionFilter.none(), false);

        equipment.replaceEquippedSelection(account.student(), account.course(), List.of());

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(PRACTICAL, itemRow(item));
        new TransactionTemplate(transactions).executeWithoutResult(status ->
                inventory.releaseReservedItemsForChallenge(account.id(), challenge));
        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals(PRACTICAL, itemRow(item));
    }

    @Test
    void anotherOrganizationCannotSeeTheAccountForTheReservation() {
        Fixture account = account(3);
        UUID item = equippedItem(account.id(), SHIELD_EFFECT, T0, 1);
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.OTHER)) {
            assertThrows(ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException.class,
                    () -> service.createChallengeReservation(account.student(), account.course(),
                            UUID.randomUUID().toString(), PRACTICAL, true, ItemSelectionFilter.none(), false));
        }
        assertEquals("EQUIPPED", itemStatus(item));
    }

    private String itemRow(UUID item) {
        return jdbc.queryForObject("SELECT equipped_row FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

    /**
     * Runs two reservations of the same account at once. The first one stops
     * right after reserving its items, with the account still locked, until
     * MySQL shows the second one waiting for that row lock; then both finish.
     * Waiting on performance_schema, not on the clock, proves that the second
     * request really met the lock (#530, TEST-07).
     * @return the first and the second response, in that order
     */
    private List<ChallengeReservationResponse> raceTwo(Fixture account, String firstChallenge,
                                                       String secondChallenge) throws Exception {
        CountDownLatch firstIsInside = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object reserved = invocation.callRealMethod();
            firstIsInside.countDown();
            assertTrue(releaseFirst.await(WAIT_SECONDS, TimeUnit.SECONDS));
            return reserved;
        }).when(inventory).reserveItemsForChallenge(any(), any(), any());
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<ChallengeReservationResponse> first = pool.submit(() -> service.createChallengeReservation(
                    account.student(), account.course(), firstChallenge, PRACTICAL, true, ItemSelectionFilter.none(), false));
            assertTrue(firstIsInside.await(WAIT_SECONDS, TimeUnit.SECONDS));
            Future<ChallengeReservationResponse> second = pool.submit(() -> service.createChallengeReservation(
                    account.student(), account.course(), secondChallenge, PRACTICAL, true, ItemSelectionFilter.none(), false));
            assertTrue(secondWaitsForTheAccountLock(), "the second request never reached the account lock");
            assertFalse(second.isDone(), "the second request must wait for the account lock");
            releaseFirst.countDown();
            return List.of(first.get(WAIT_SECONDS, TimeUnit.SECONDS), second.get(WAIT_SECONDS, TimeUnit.SECONDS));
        } finally {
            releaseFirst.countDown();
            pool.shutdownNow();
        }
    }

    // Polls until a transaction waits for a student_accounts row lock, up to WAIT_SECONDS.
    private static boolean secondWaitsForTheAccountLock() throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(WAIT_SECONDS);
        while (System.nanoTime() < deadline) {
            if (rowLockWaitsOn("student_accounts") > 0) {
                return true;
            }
            TimeUnit.MILLISECONDS.sleep(LOCK_WAIT_POLL_MILLIS);
        }
        return false;
    }

    private Fixture account(int currentLives) {
        Fixture account = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(),
                UUID.randomUUID().toString());
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id, current_lives,"
                        + " is_active, created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', "
                            + "?, ?, ?, ?, ?, ?, ?)",
                account.id().toString(), account.student(), account.course(), UUID.randomUUID().toString(),
                currentLives, true, USER, USER);
        createdAccounts.add(account.id());
        return account;
    }

    private UUID equippedItem(UUID account, String scope) {
        UUID item = UUID.randomUUID();
        jdbc.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,"
                        + " applicable_challenge_scope, order_id, status, equipped_row, max_charges, remaining_uses, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, 'Escudo', 'SHIELD', 'ABSORB_FAILURE', ?, ?,"
                        + " 'EQUIPPED', 'PRACTICAL', 1, 1, ?, ?)",
                item.toString(), account.toString(), UUID.randomUUID().toString(), scope,
                UUID.randomUUID().toString(), USER, USER);
        return item;
    }

    /** An EQUIPPED item with a chosen effect, creation instant and charges left (of 3). */
    private UUID equippedItem(UUID account, String effect, Instant created, int remainingUses) {
        UUID item = UUID.randomUUID();
        jdbc.update("INSERT INTO inventory_items (id, account_id, catalog_item_id, item_name, item_type, item_effect,"
                        + " applicable_challenge_scope, multiplier, order_id, status, equipped_row, max_charges,"
                        + " remaining_uses, created_datetime, created_user, last_updated_user)"
                        + " VALUES (?, ?, ?, 'Item', 'SHIELD', ?, 'ALL', ?, ?, 'EQUIPPED', 'PRACTICAL', 3, ?, ?, ?, ?)",
                item.toString(), account.toString(), UUID.randomUUID().toString(), effect,
                InventoryItemFixtures.factorFor(effect), UUID.randomUUID().toString(), remainingUses,
                Timestamp.from(created), USER, USER);
        return item;
    }

    /** An EQUIPPED boost credited before tpi-accounting#439: it has no factor, on purpose. */
    private UUID boostWithoutFactor(UUID account, String effect, Instant created) {
        UUID boost = equippedItem(account, effect, created, 1);
        InventoryItemFixtures.removeFactor(jdbc, boost);
        return boost;
    }

    private int reservedLives(UUID account) {
        return jdbc.queryForObject("SELECT reserved_lives FROM student_accounts WHERE id = ?", Integer.class,
                account.toString());
    }

    private String reservedChallengeId(UUID item) {
        return jdbc.queryForObject("SELECT reserved_challenge_id FROM inventory_items WHERE id = ?", String.class,
                item.toString());
    }

    private String itemStatus(UUID item) {
        return jdbc.queryForObject("SELECT status FROM inventory_items WHERE id = ?", String.class, item.toString());
    }

    /** Account inserted as a fixture. */
    private record Fixture(UUID id, String student, String course) {
    }
}
