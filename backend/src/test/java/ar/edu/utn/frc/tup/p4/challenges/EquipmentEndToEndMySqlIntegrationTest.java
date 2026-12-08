package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The equipment over HTTP against the real database (docs/test-plans/08: INV-06, INV-20 to INV-26, INV-28, INV-29,
 * INV-43, INV-44 and INV-62). The existing tests cover the security with the service mocked and the service without
 * HTTP; this class joins both. The selection is judged item by item: one that cannot be equipped comes back in
 * {@code rejected} and the rest of the selection still applies.
 */
class EquipmentEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;
    private static final String EQUIPPED = "/courses/{c}/accounts/me/items/equipped";

    private Fixture account;

    @BeforeEach
    void aStudentWithCoins() {
        account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, UUID.randomUUID().toString(), "APPROVED", "100.00", null));
    }

    /** The cleanup of this class's revocations, which point at the account. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM revoked_orders WHERE account_id = ?", accountId.toString());
        super.deleteDomainData(accountId);
    }

    // INV-20
    @Test
    void aSelectionEquipsItsItemsPublishesNothingAndAuditsOnlyCounts() throws Exception {
        UUID first = bought("10.00");
        UUID second = bought("10.00");
        Map<String, Integer> before = outboxEventTypes(account);

        selectInDifferentRows(account, first, second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped.length()").value(2))
                .andExpect(jsonPath("$.rejected").isEmpty());

        assertAll(
                () -> assertEquals("EQUIPPED", itemStatus(first)),
                () -> assertEquals("EQUIPPED", itemStatus(second)),
                () -> assertPublished(account, before, Map.of()));
        String trail = mvc.perform(asAdmin(get(API + "/courses/{c}/accounts/{s}/audit-trail", account.course(),
                        account.student()), ORG).param("size", "100"))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode line = null;
        for (JsonNode entry : mapper.readTree(trail).get("content")) {
            if ("ITEMS_EQUIPMENT_UPDATED".equals(entry.get("action").asText())) {
                line = entry;
                break;
            }
        }
        assertEquals("2", line.path("details").path("equipped").asText());
        assertFalse(line.toString().contains(first.toString()), "counts, never the list of ids");
    }

    // INV-21, INV-22 and INV-23
    @Test
    void theSelectionIsCompleteSoWhatIsNotListedIsUnequippedAndRepeatingItChangesNothing() throws Exception {
        UUID first = bought("10.00");
        UUID second = bought("10.00");
        selectInDifferentRows(account, first, second).andExpect(status().isOk());

        select(account, second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unequipped[0]").value(first.toString()));
        assertAll(
                () -> assertEquals("AVAILABLE", itemStatus(first)),
                () -> assertEquals("EQUIPPED", itemStatus(second)));

        select(account, second)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.unequipped").isEmpty())
                .andExpect(jsonPath("$.rejected").isEmpty());
        assertEquals("EQUIPPED", itemStatus(second), "the same request again changes nothing");

        select(account).andExpect(status().isOk());
        assertEquals("AVAILABLE", itemStatus(second), "an empty selection unequips everything");
    }

    // INV-24: PENDING and RELEASED holds, next to an item that can be equipped.
    @Test
    void anItemWhosePurchaseIsNotConfirmedIsRejectedAndTheRestOfTheSelectionApplies() throws Exception {
        UUID paid = bought("10.00");
        String pendingOrder = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, pendingOrder, "5.00"));
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, shieldConfirmed(account, pendingOrder, 1));
        UUID pending = itemOf(pendingOrder);
        String releasedOrder = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "HOLD_CREATE_REQUESTED", MARKET, account,
                holdCreate(account, releasedOrder, "5.00"));
        dispatch(ACCOUNTING_EVENTS, "HOLD_RELEASE_REQUESTED", MARKET, account, """
                {"hold_id": "%s", "release_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(holdOf(releasedOrder)));
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, shieldConfirmed(account, releasedOrder, 1));
        UUID released = itemOf(releasedOrder);

        select(account, paid, pending, released)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped[0]").value(paid.toString()))
                .andExpect(jsonPath("$.rejected.length()").value(2))
                .andExpect(jsonPath("$.rejected[0].reason").value("PURCHASE_NOT_CONFIRMED"))
                .andExpect(jsonPath("$.rejected[1].reason").value("PURCHASE_NOT_CONFIRMED"));

        assertAll(
                () -> assertEquals("EQUIPPED", itemStatus(paid)),
                () -> assertEquals("AVAILABLE", itemStatus(pending)),
                () -> assertEquals("AVAILABLE", itemStatus(released)));
    }

    // INV-25
    @Test
    void anItemOfAnotherStudentOrOfAnotherCohortIsNotOwned() throws Exception {
        Fixture other = enroll(ORG, UUID.randomUUID().toString(), account.course());
        credit(other, "100.00");
        UUID ofAnotherStudent = buyAndEquipShield(other, ORG, "10.00", 1);
        Fixture myOtherCohort = enroll(ORG, account.student(), UUID.randomUUID().toString());
        credit(myOtherCohort, "100.00");
        UUID ofAnotherCohort = buyAndEquipShield(myOtherCohort, ORG, "10.00", 1);

        select(account, ofAnotherStudent, ofAnotherCohort)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped").isEmpty())
                .andExpect(jsonPath("$.rejected[0].reason").value("ITEM_NOT_OWNED_BY_STUDENT"))
                .andExpect(jsonPath("$.rejected[1].reason").value("ITEM_NOT_OWNED_BY_STUDENT"));

        assertAll("they stay as their owners left them",
                () -> assertEquals("EQUIPPED", itemStatus(ofAnotherStudent)),
                () -> assertEquals("EQUIPPED", itemStatus(ofAnotherCohort)));
    }

    // INV-26 and INV-44
    @Test
    void reservedConsumedAndRevokedItemsCannotBeEquippedAndAReservedOneIsNeverUnequipped() throws Exception {
        UUID consumed = bought("10.00");
        select(account, consumed).andExpect(status().isOk());
        String spent = UUID.randomUUID().toString();
        reserve(account, spent).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, spent, "DISAPPROVE", "0", consumed));
        assertEquals("CONSUMED", itemStatus(consumed));
        UUID revoked = bought("10.00");
        revoke(jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?", String.class,
                revoked.toString()));
        assertEquals("REVOKED", itemStatus(revoked));
        UUID reserved = bought("10.00");
        select(account, reserved).andExpect(status().isOk());
        reserve(account, UUID.randomUUID().toString()).andExpect(status().isCreated());
        assertEquals("RESERVED", itemStatus(reserved));

        // Not listed: a reservation in course is not unequipped.
        select(account).andExpect(status().isOk());
        assertEquals("RESERVED", itemStatus(reserved));

        // Listed: the reserved one stays as it is in its row; the other two are rejected.
        select(account, reserved, consumed, revoked)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped").isEmpty())
                .andExpect(jsonPath("$.rejected.length()").value(2));
        assertAll(
                () -> assertEquals("RESERVED", itemStatus(reserved)),
                () -> assertEquals("CONSUMED", itemStatus(consumed)),
                () -> assertEquals("REVOKED", itemStatus(revoked)));
    }

    // INV-28: duplicated ids are not an error, the request record counts them once.
    @Test
    void anInvalidBodyIsABadRequestAndADuplicatedIdCountsOnce() throws Exception {
        for (String body : new String[] {"{}", "{\"items\": \"x\"}", "{\"items\": [{\"item_instance_id\": \"nope\","
                + " \"row\": \"PRACTICAL\"}]}", "{\"items\": [null]}", "{\"items\": [{\"item_instance_id\": null,"
                + " \"row\": \"PRACTICAL\"}]}", "not json"}) {
            mvc.perform(asStudent(put(API + EQUIPPED, account.course()), account.student(), ORG)
                            .contentType(MediaType.APPLICATION_JSON).content(body))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.status").value(400));
        }
        UUID item = bought("10.00");

        select(account, item, item)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped.length()").value(1));
    }

    // INV-29
    @Test
    void anInactiveAccountCannotEquip() throws Exception {
        UUID item = bought("10.00");
        unenroll(ORG, account);

        select(account, item)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.error").value("ACCOUNT_INACTIVE"));
    }

    // INV-06 and INV-43: the revocation can arrive before the purchase it cancels.
    @Test
    void aRevocationThatArrivesBeforeThePurchaseMakesThePurchaseFail() {
        String order = UUID.randomUUID().toString();

        revoke(order);

        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM revoked_orders WHERE account_id = ?"
                + " AND order_id = ?", Integer.class, account.id().toString(), order));
        dispatch(MARKET_EVENTS, "ITEM_CONFIRMED", MARKET, account, shieldConfirmed(account, order, 1));
        assertAll(
                () -> assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items"
                        + " WHERE order_id = ?", Integer.class, order), "no item is born"),
                () -> assertEquals("ORDER_REVOKED", outboxPayload(account, "ITEM_CREDIT_FAILED")
                        .path("reason").asText()));
    }

    // INV-62
    @Test
    void theEquipSummaryIsForAServiceAnAdministratorAndTheStudentItself() throws Exception {
        UUID item = bought("10.00");
        select(account, item).andExpect(status().isOk());
        String route = API + "/courses/{c}/accounts/{s}/equip-summary";

        mvc.perform(asReadingService(get(route, account.course(), account.student()), ORG))
                .andExpect(status().isOk());
        mvc.perform(asAdmin(get(route, account.course(), account.student()), ORG)).andExpect(status().isOk());
        String own = mvc.perform(asStudent(get(route, account.course(), account.student()), account.student(), ORG))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        assertTrue(own.contains(item.toString()), own);
        mvc.perform(asStudent(get(route, account.course(), account.student()), UUID.randomUUID().toString(), ORG))
                .andExpect(status().isForbidden());
    }

    // ---- helpers ---------------------------------------------------------------------------

    /** A paid shield of one charge, not equipped: the helper equips it and the empty selection undoes that. */
    private UUID bought(String price) throws Exception {
        UUID item = buyAndEquipShield(account, ORG, price, 1);
        select(account).andExpect(status().isOk());
        return item;
    }


    private void revoke(String order) {
        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(UUID.randomUUID(), order, account.student(), account.course()));
    }

    private ResultActions select(Fixture who, UUID... items) throws Exception {
        return mvc.perform(asStudent(put(API + EQUIPPED, who.course()), who.student(), ORG)
                .contentType(MediaType.APPLICATION_JSON).content(equipBody(items)));
    }

    private ResultActions selectInDifferentRows(Fixture who, UUID practical, UUID theoretical) throws Exception {
        return mvc.perform(asStudent(put(API + EQUIPPED, who.course()), who.student(), ORG)
                .contentType(MediaType.APPLICATION_JSON).content("""
                        {"items": [{"item_instance_id": "%s", "row": "PRACTICAL"},
                                   {"item_instance_id": "%s", "row": "THEORETICAL"}]}
                        """.formatted(practical, theoretical)));
    }
}
