package ar.edu.utn.frc.tup.p4.challenges;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Reservation and equipment end to end (docs/test-plans/04 RSV-04, RSV-22 and 08 INV-27): what an attempt can
 * reserve depends on the lives at stake and on the state of each item.
 */
class ReservationInventoryEndToEndMySqlIntegrationTest extends AbstractAccountingEndToEndTest {

    private static final String ORG = TestOrganizations.TEST_ORGANIZATION_ID;

    // RSV-04: without lives a life cannot be put at stake, but an attempt without a life at stake can start.
    @Test
    void aStudentWithoutLivesCanStillStartAnAttemptWithoutALifeAtStake() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        for (int lost = 0; lost < INITIAL_LIVES; lost++) {
            String attempt = UUID.randomUUID().toString();
            reserve(account, attempt).andExpect(status().isCreated());
            dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                    completed(account, attempt, "DISAPPROVE", "0", null));
        }
        assertEquals(0, intColumn(account, "current_lives"));
        reserve(account, UUID.randomUUID().toString(), true)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.reason").value("INSUFFICIENT_LIVES"));

        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt, false)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.life_hold_id").doesNotExist());

        assertAll(
                () -> assertEquals(0, intColumn(account, "reserved_lives")),
                () -> assertEquals(INITIAL_LIVES, holdCount(account), "only the holds of the lost attempts"));
    }

    // RSV-22: a consumed item and a revoked one are never reserved again.
    @Test
    void aConsumedItemAndARevokedItemAreNeverReserved() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        // A one-charge shield spent on a failed attempt ends CONSUMED.
        UUID consumed = buyAndEquipShield(account, ORG, "10.00", 1);
        String spent = UUID.randomUUID().toString();
        reserve(account, spent).andExpect(status().isCreated());
        dispatch(CHALLENGES_EVENTS, "CHALLENGE_COMPLETED", MOTOR, account,
                completed(account, spent, "DISAPPROVE", "0", consumed));
        // An equipped shield whose purchase Market revokes ends REVOKED. Revoking a purchase whose hold was
        // confirmed is only the way to reach the state here, not a claim that Market would do it.
        UUID revoked = buyAndEquipShield(account, ORG, "10.00", 2);
        String revokedOrder = jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?",
                String.class, revoked.toString());
        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(UUID.randomUUID(), revokedOrder, account.student(), account.course()));
        assertAll("before the next attempt",
                () -> assertEquals("CONSUMED", itemStatus(consumed)),
                () -> assertEquals("REVOKED", itemStatus(revoked)));

        String next = UUID.randomUUID().toString();
        reserve(account, next).andExpect(status().isCreated());

        assertAll(
                () -> assertEquals("CONSUMED", itemStatus(consumed)),
                () -> assertEquals("REVOKED", itemStatus(revoked)),
                () -> assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inventory_items"
                        + " WHERE account_id = ? AND reserved_challenge_id = ?", Integer.class,
                        account.id().toString(), next)));
    }

    // INV-27: a second instance of the effect in one row is rejected before reservation.
    @Test
    void twoShieldsOfTheSameEffectCannotBothBeEquippedInOneRow() throws Exception {
        Fixture account = enroll(ORG, UUID.randomUUID().toString(), UUID.randomUUID().toString());
        credit(account, "100.00");
        UUID older = buyAndEquipShield(account, ORG, "10.00", 1);
        UUID newer = buyAndEquipShield(account, ORG, "10.00", 1);

        mvc.perform(asStudent(put(API + "/courses/{c}/accounts/me/items/equipped", account.course()),
                        account.student(), ORG).contentType(MediaType.APPLICATION_JSON)
                        .content(equipBody(older, newer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.equipped.length()").value(1))
                .andExpect(jsonPath("$.rejected[0].code").value("ACCOUNTING_ITEM_DUPLICATE_EFFECT_IN_ROW"));

        List<String> before = List.of(itemStatus(older), itemStatus(newer));
        assertTrue(before.contains("EQUIPPED") && before.contains("AVAILABLE"), before.toString());
        String attempt = UUID.randomUUID().toString();
        reserve(account, attempt).andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1));
        List<String> after = List.of(itemStatus(older), itemStatus(newer));
        assertTrue(after.contains("RESERVED") && after.contains("AVAILABLE"), after.toString());
    }
}
