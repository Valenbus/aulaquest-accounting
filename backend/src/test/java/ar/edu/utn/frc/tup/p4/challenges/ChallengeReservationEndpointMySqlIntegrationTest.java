package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics;
import ar.edu.utn.frc.tup.p4.support.InventoryItemFixtures;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import io.micrometer.core.instrument.MeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The HTTP side of the reservation, through the real endpoint and security chain, against the
 * real database: who can call it, every rejection with the {@code {reason, code, message}} shape
 * Motor expects, and the retry of an attempt that already has a hold. The atomicity and the races of
 * the reservation itself are in {@code ChallengeReservationMySqlIntegrationTest}.
 */
class ChallengeReservationEndpointMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    @Autowired
    private MeterRegistry meterRegistry;

    @Autowired
    private PlatformTransactionManager transactionManager;

    // ---- who can call it -------------------------------------------------------------------

    @Test
    void anAnonymousCallerIsUnauthorizedAndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        mvc.perform(post(reservationRoute(account.course()))
                        .contentType("application/json")
                        .content(reserveBody(account, UUID.randomUUID().toString(), true)))
                .andExpect(status().isUnauthorized());

        assertEquals(0, holdCount(account));
    }

    @Test
    void aUserWhoIsNotAServiceIsForbiddenAndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        mvc.perform(post(reservationRoute(account.course()))
                        .contentType("application/json")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Roles", "ADMIN")
                        .content(reserveBody(account, UUID.randomUUID().toString(), true)))
                .andExpect(status().isForbidden());

        assertEquals(0, holdCount(account));
        assertEquals(0, intColumn(account, "reserved_lives"));
    }

    // ---- rejections ------------------------------------------------------------------------

    @Test
    void anAccountWithoutAvailableLivesIsRejectedWithTheContractShape() throws Exception {
        Fixture account = account(0);

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));

        assertEquals(0, holdCount(account));
    }

    @Test
    void anUnknownAccountIs404WithTheContractShape() throws Exception {
        Fixture ghost = new Fixture(UUID.randomUUID(), UUID.randomUUID().toString(), UUID.randomUUID().toString());

        reserve(ghost, UUID.randomUUID().toString())
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void anInactiveAccountIs409AndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        // Only is_active is cleared; the real deactivation also releases the holds. Defensive check of the 409,
        // to redo with the real deactivation once AccountCoinReservationsPort exists.
        deactivate(account);

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_INACTIVE"));

        assertEquals(0, holdCount(account));
        assertEquals(0, intColumn(account, "reserved_lives"));
    }

    @Test
    void anInactiveAccountWithoutALifeAtStakeIs409AndKeepsItsEquippedItem() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        deactivate(account);

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_INACTIVE"));

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(item));
    }

    @Test
    void aRetryWithAHoldOnAnAccountThatBecameInactiveIs409AsInactive() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        deactivate(account);

        reserve(account, attempt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("ACCOUNT_INACTIVE"));

        assertEquals(1, holdCount(account));
        assertEquals(1, intColumn(account, "reserved_lives"));
    }

    @Test
    void aChallengeIdLongerThanThirtySixCharactersIs400AndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String tooLong = "a".repeat(37);

        reserveRaw(account.course(), reserveBody(account, tooLong, true))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
        assertEquals(0, intColumn(account, "reserved_lives"));
    }

    @Test
    void reservingAnAttemptThatWasAlreadySettledIs409AndChangesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));

        // Fixes the result; the tests without a hold are the ones that prove the registry.
        // The id of a settled attempt is dead: Motor has to retry with a new one.
        reserve(account, attempt)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"));

        assertEquals("RELEASED", holdStatus(account, attempt));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals(1, holdCount(account));
    }

    @Test
    void reservingASettledAttemptWithoutAHoldIs409AndReservesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, attempt, "APPROVED", "50.00", null));
        assertBackInItsRow(item);

        assertAClosedAttemptIsNotReservedAgain(account, attempt, item);
    }

    @Test
    void reservingAnAbortedAttemptWithoutAHoldIs409AndReservesNothing() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));
        assertBackInItsRow(item);

        assertAClosedAttemptIsNotReservedAgain(account, attempt, item);
    }

    // Known limit: no backfill, so an attempt closed before the table is accepted.
    @Test
    void anAttemptClosedBeforeTheRegistryExistedIsStillReservedAgain() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());
        // The items are released as an abort would, but nothing is written in the registry.
        new TransactionTemplate(transactionManager).executeWithoutResult(status ->
                inventorySpy.releaseReservedItemsForChallenge(account.id(), attempt));
        assertBackInItsRow(item);

        assertEquals(0, settlementRows(account, attempt), "the attempt never had a row");
        reserve(account, attempt, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(attempt, reservedChallengeId(item));
    }

    @Test
    void aMissingLifeAtStakeIs400AndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String body = """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL", "content_type": "PRACTICAL"}
                """.formatted(account.student(), UUID.randomUUID());

        reserveRaw(account.course(), body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(item));
    }

    @Test
    void aLifeAtStakeThatIsNotABooleanIs400() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String body = """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": "maybe"}
                """.formatted(account.student(), UUID.randomUUID());

        reserveRaw(account.course(), body)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
    }

    @Test
    void anUnreadableBodyIs400() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        reserveRaw(account.course(), "{not a json")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
    }

    // ---- life at stake ---------------------------------------------------------------------

    @Test
    void theResponseHasNoExpirationBecauseTheReservationDoesNotExpire() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").isNotEmpty())
                .andExpect(jsonPath("$.expiresAt").doesNotExist());
    }

    @Test
    void withoutALifeAtStakeOnlyTheItemsAreReservedAndThereIsNoHold() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();

        String body = reserve(account, attempt, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()))
                .andExpect(jsonPath("$.expiresAt").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        assertTrue(mapper.readTree(body).get("life_hold_id").isNull());
        assertEquals(0, holdCount(account));
        assertEquals(0, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
        assertEquals(attempt, reservedChallengeId(item));
    }

    @Test
    void withoutALifeAtStakeAnAccountWithoutLivesCanStillStartTheAttempt() throws Exception {
        Fixture account = account(0);
        UUID item = buyAndEquipItem(account);

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals(0, holdCount(account));
    }

    @Test
    void withoutALifeAtStakeAndWithoutEquippedItemsNothingIsReservedAndItIsStillCreated() throws Exception {
        Fixture account = account(INITIAL_LIVES);

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items").isEmpty());

        assertEquals(0, holdCount(account));
    }

    @Test
    void retryingWithoutALifeAtStakeReturnsTheSameItemsAndReservesNothingElse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        // By now the item is no longer EQUIPPED: the retry is recognized by the items reserved for the attempt.
        reserve(account, attempt, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals(0, holdCount(account));
        assertEquals("RESERVED", itemStatus(item));
    }

    @Test
    void anAbortWithoutAHoldReleasesTheItemsOfTheAttempt() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false).andExpect(status().isCreated());

        dispatch(CHALLENGES_EVENTS, "CHALLENGE_ABORTED", MOTOR, account, aborted(account, attempt));

        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        assertEquals(0, holdCount(account));
    }

    // ---- retry -----------------------------------------------------------------------------

    @Test
    void reservingTheSameAttemptTwiceReturnsTheSameHoldAndReservesOneLife() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();

        String first = reserve(account, attempt).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        String retry = reserve(account, attempt)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()))
                .andReturn().getResponse().getContentAsString();

        assertEquals(mapper.readTree(first).get("life_hold_id").asText(), mapper.readTree(retry).get("life_hold_id")
                .asText());
        assertEquals(1, holdCount(account));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(item));
    }
    // ---- item_filter (issue #188, G09-HU43) ---------------------------------------------------

    @Test
    void itemsNotAllowedAnswersAnEmptyListAndKeepsTheLifeHold() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);

        reserveWithFilter(account, UUID.randomUUID().toString(), true, "{\"items_allowed\": false}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").isNotEmpty())
                .andExpect(jsonPath("$.reserved_items").isEmpty());

        assertEquals(1, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    @Test
    void withAShieldAndABoostEquippedOnlyTheShieldIsReservedWhenOnlyItsEffectIsAllowed() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID boost = buyAndEquipItem(account);

        reserveWithFilter(account, UUID.randomUUID().toString(), true,
                "{\"items_allowed\": true, \"allowed_effects\": [\"ABSORB_FAILURE\"], \"max_items\": 1}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(shield.toString()))
                .andExpect(jsonPath("$.reserved_items[0].effect").value("ABSORB_FAILURE"));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
    }

    @Test
    void severalEligibleItemsAndAMaximumOfOneAlwaysKeepTheSameInstance() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID newer = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID older = buyAndEquipItem(account, "BOOST_XP", "BOOST_XP");
        // Fixed instants: the order must not depend on how fast the two purchases ran.
        setCreatedDatetime(newer, "2026-10-01 10:00:10.000000");
        setCreatedDatetime(older, "2026-10-01 10:00:00.000000");
        String attempt = UUID.randomUUID().toString();

        reserveWithFilter(account, attempt, false, "{\"max_items\": 1}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(older.toString()));
        reserveWithFilter(account, attempt, false, "{\"max_items\": 1}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(older.toString()));

        assertEquals("RESERVED", itemStatus(older));
        assertEquals("EQUIPPED", itemStatus(newer));
    }

    @Test
    void aMaximumOfZeroAnswersAnEmptyList() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);

        reserveWithFilter(account, UUID.randomUUID().toString(), false, "{\"max_items\": 0}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items").isEmpty());

        assertEquals("EQUIPPED", itemStatus(shield));
    }

    @Test
    void resendingTheSameAttemptReturnsTheSameInstancesAndHoldsNothingNew() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID boost = buyAndEquipItem(account);
        String attempt = UUID.randomUUID().toString();
        String filter = "{\"allowed_effects\": [\"ABSORB_FAILURE\"]}";
        String first = reserveWithFilter(account, attempt, true, filter).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();

        String retry = reserveWithFilter(account, attempt, true, filter).andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andReturn().getResponse().getContentAsString();

        assertEquals(mapper.readTree(first), mapper.readTree(retry));
        assertEquals(1, holdCount(account));
        assertEquals(1, intColumn(account, "reserved_lives"));
        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("EQUIPPED", itemStatus(boost));
    }

    @Test
    void withoutAnItemFilterTheBehaviourIsTheOneBeforeTheFilter() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID boost = buyAndEquipItem(account);

        reserve(account, UUID.randomUUID().toString(), true)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(2));

        assertEquals("RESERVED", itemStatus(shield));
        assertEquals("RESERVED", itemStatus(boost));
    }

    @Test
    void anInvalidItemFilterIs400AndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);

        reserveWithFilter(account, UUID.randomUUID().toString(), true, "{\"max_items\": -1}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    @ParameterizedTest
    @ValueSource(strings = {"practical", " PRACTICAL", "EXAM", ""})
    void anInvalidContentTypeIs400AndNothingIsReserved(String contentType) throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        double invalid = reservations("rejected", "invalid_request");

        reserveRaw(account.course(), """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "%s", "life_at_stake": true}
                """.formatted(account.student(), UUID.randomUUID(), contentType))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(shield));
        assertEquals(1, reservations("rejected", "invalid_request") - invalid);
    }

    @Test
    void anInvalidChallengeTypeIs400AndNothingIsReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);

        reserveRaw(account.course(), """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "normal",
                 "content_type": "PRACTICAL", "life_at_stake": true}
                """.formatted(account.student(), UUID.randomUUID()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.reason").value("INVALID_REQUEST"));

        assertEquals(0, holdCount(account));
        assertEquals("EQUIPPED", itemStatus(shield));
    }

    private ResultActions reserveWithFilter(Fixture account, String attempt, boolean lifeAtStake, String itemFilter)
            throws Exception {
        return reserveRaw(account.course(), """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": %b, "item_filter": %s}
                """.formatted(account.student(), attempt, lifeAtStake, itemFilter));
    }

    private void setCreatedDatetime(UUID item, String datetime) {
        jdbcTemplate.update("UPDATE inventory_items SET created_datetime = ? WHERE id = ?", datetime,
                item.toString());
    }

    // ---- is_exam and usable_in_exams (tpi-market#352) -------------------------------------

    @Test
    void anItemNotUsableInExamsIsReservedWhenIsExamIsFalse() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItemNotForExams(account);

        reserveWithIsExam(account, UUID.randomUUID().toString(), "false")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals("RESERVED", itemStatus(item));
    }

    @Test
    void anItemNotUsableInExamsStaysEquippedWhenIsExamIsTrueAndTheLifeIsStillReserved() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID item = buyAndEquipItemNotForExams(account);

        reserveWithIsExam(account, UUID.randomUUID().toString(), "true")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").isNotEmpty())
                .andExpect(jsonPath("$.reserved_items").isEmpty());

        assertEquals("EQUIPPED", itemStatus(item));
        assertEquals(1, holdCount(account));
    }

    @Test
    void aRetryWithAHoldKeepsWhatWasReservedWhateverIsExamSays() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        UUID item = buyAndEquipItemNotForExams(account);
        reserveWithIsExam(account, attempt, "false").andExpect(status().isCreated());

        reserveWithIsExam(account, attempt, "true")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(item.toString()));

        assertEquals("RESERVED", itemStatus(item));
        assertEquals(1, holdCount(account));
    }

    // ---- row of the backpack (2026-10-25) --------------------------------------------------

    @Test
    void theReservationTakesOnlyTheItemsOfTheRowTheStudentChoseForThatChallengeType() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        // Two units of the same "every challenge" shield: one per row, through the PUT of the student.
        UUID forTheory = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        mvc.perform(put("/api/accounting/courses/" + account.course() + "/accounts/me/items/equipped")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Principal-Type", "user")
                        .header("X-User-Id", account.student())
                        .header("X-User-Roles", "ALUMNO")
                        .content("""
                                {"items": [{"item_instance_id": "%s", "row": "THEORETICAL"}]}
                                """.formatted(forTheory)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected").isEmpty());
        UUID forPractice = buyAndEquipItem(account, InventoryItemFixtures.SHIELD, InventoryItemFixtures.ABSORB_FAILURE);
        mvc.perform(put("/api/accounting/courses/" + account.course() + "/accounts/me/items/equipped")
                        .contentType(MediaType.APPLICATION_JSON)
                        .header("X-Principal-Type", "user")
                        .header("X-User-Id", account.student())
                        .header("X-User-Roles", "ALUMNO")
                        .content("""
                                {"items": [{"item_instance_id": "%s", "row": "THEORETICAL"},
                                           {"item_instance_id": "%s", "row": "PRACTICAL"}]}
                                """.formatted(forTheory, forPractice)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rejected").isEmpty());
        assertEquals("THEORETICAL", jdbcTemplate.queryForObject(
                "SELECT equipped_row FROM inventory_items WHERE id = ?", String.class, forTheory.toString()));

        reserve(account, UUID.randomUUID().toString(), false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(forPractice.toString()));

        assertEquals("EQUIPPED", itemStatus(forTheory));
        assertEquals("RESERVED", itemStatus(forPractice));
        assertEquals("PRACTICAL", jdbcTemplate.queryForObject(
                "SELECT equipped_row FROM inventory_items WHERE id = ?", String.class, forPractice.toString()));
    }

    private UUID buyAndEquipItemNotForExams(Fixture account) {
        UUID item = buyAndEquipItem(account);
        jdbcTemplate.update("UPDATE inventory_items SET usable_in_exams = 0 WHERE id = ?", item.toString());
        return item;
    }

    private ResultActions reserveWithIsExam(Fixture account, String attempt, String isExam) throws Exception {
        return reserveRaw(account.course(), """
                {"student_id": "%s", "challenge_id": "%s", "challenge_type": "NORMAL",
                 "content_type": "PRACTICAL", "life_at_stake": true, "is_exam": %s}
                """.formatted(account.student(), attempt, isExam));
    }

    // ---- metric (G12-HU32 T19) -------------------------------------------------------------

    @Test
    void aReservationAndItsRetryCountAsCreatedAndRetried() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        String attempt = UUID.randomUUID().toString();
        double created = reservations("created", "none");
        double retried = reservations("retried", "none");

        reserve(account, attempt).andExpect(status().isCreated());
        reserve(account, attempt).andExpect(status().isCreated());

        assertEquals(1, reservations("created", "none") - created, "the first call reserves");
        assertEquals(1, reservations("retried", "none") - retried, "the second one answers the same hold");
    }

    @Test
    void aRejectionCountsWithTheReasonInTheAnswerAndNothingAsCreated() throws Exception {
        Fixture account = account(0);
        double rejected = reservations("rejected", "insufficient_lives");
        double created = reservations("created", "none");

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));

        assertEquals(1, reservations("rejected", "insufficient_lives") - rejected);
        assertEquals(0, reservations("created", "none") - created, "the transaction rolled back");
    }

    @Test
    void anUnreadableBodyCountsAsAnInvalidRequest() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        double invalid = reservations("rejected", "invalid_request");

        reserveRaw(account.course(), "{not a json").andExpect(status().isBadRequest());

        assertEquals(1, reservations("rejected", "invalid_request") - invalid);
    }

    /** The closure gave the item back: it is equipped, ready to be reserved again. */
    private void assertBackInItsRow(UUID item) {
        assertEquals("EQUIPPED", itemStatus(item), "the closure returned the item to its row");
    }

    private void assertAClosedAttemptIsNotReservedAgain(Fixture account, String attempt, UUID item)
            throws Exception {
        double rejected = reservations("rejected", "challenge_already_resolved");
        double created = reservations("created", "none");
        double retried = reservations("retried", "none");
        Map<String, Integer> published = outboxEventTypes(account);

        reserve(account, attempt, false)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("CHALLENGE_ALREADY_RESOLVED"));

        assertEquals("EQUIPPED", itemStatus(item));
        assertNull(reservedChallengeId(item));
        assertEquals(0, holdCount(account));
        assertEquals(published, outboxEventTypes(account), "nothing is published");
        assertEquals(1, reservations("rejected", "challenge_already_resolved") - rejected);
        assertEquals(0, reservations("created", "none") - created);
        assertEquals(0, reservations("retried", "none") - retried);
    }

    private double reservations(String result, String reason) {
        return meterRegistry.get(ChallengeReservationMetrics.RESERVATIONS)
                .tag("result", result).tag("reason", reason).counter().count();
    }
}
