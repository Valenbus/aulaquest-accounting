package ar.edu.utn.frc.tup.p4.challenges;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A revoked item never enters a challenge reservation, and it does not take the
 * "one item per effect" place of a live item. Market takes the item back
 * (ITEM_REVOKE_REQUESTED) through the common dispatcher, as the Kafka listener
 * does; the reservation is Motor's call. Items are bought and equipped through
 * the real handlers, never inserted by hand.
 */
class ChallengeReservationRevokedItemMySqlIntegrationTest extends AbstractChallengeFlowMySqlIntegrationTest {

    private static final String XP_BOOST = "BOOST_XP";

    /** An order revoked before its item leaves a row in revoked_orders, which points at the account. */
    @Override
    protected void deleteDomainData(UUID accountId) {
        jdbcTemplate.update("DELETE FROM revoked_orders WHERE account_id = ?", accountId.toString());
        jdbcTemplate.update("DELETE FROM revoked_orders_audit WHERE account_id = ?", accountId.toString());
        super.deleteDomainData(accountId);
    }

    @Test
    void aRevokedItemIsNotReservedAndTheOtherOfADifferentEffectIs() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID shield = buyAndEquipItem(account, SHIELD, ABSORB_FAILURE);
        UUID xp = buyAndEquipItem(account, XP_BOOST, XP_BOOST);
        revoke(account, shield);

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(xp.toString()));

        assertEquals("REVOKED", itemStatus(shield));
        assertNull(reservedChallengeId(shield));
        assertEquals("RESERVED", itemStatus(xp));
    }

    @Test
    void aRevokedItemDoesNotTakeTheOnePerEffectPlaceFromTheLiveOne() throws Exception {
        Fixture account = account(INITIAL_LIVES);
        UUID oldestRevoked = buyAndEquipItem(account, XP_BOOST, XP_BOOST);
        // Equipping a second one of the same effect in the row is refused, so free the row first.
        revoke(account, oldestRevoked);
        UUID live = buyAndEquipItem(account, XP_BOOST, XP_BOOST);

        reserve(account, UUID.randomUUID().toString())
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.reserved_items.length()").value(1))
                .andExpect(jsonPath("$.reserved_items[0].item_instance_id").value(live.toString()));

        assertEquals("REVOKED", itemStatus(oldestRevoked));
        assertNull(reservedChallengeId(oldestRevoked));
        assertEquals("RESERVED", itemStatus(live));
    }

    /** Market takes the item back for a purchase that was not completed. */
    private void revoke(Fixture account, UUID item) {
        String order = jdbcTemplate.queryForObject("SELECT order_id FROM inventory_items WHERE id = ?",
                String.class, item.toString());
        String eventId = UUID.randomUUID().toString();
        dispatch(ACCOUNTING_EVENTS, "ITEM_REVOKE_REQUESTED", MARKET, account, """
                {"correlation_id": "%s", "order_id": "%s", "student_id": "%s", "course_id": "%s",
                 "revoke_reason": "PURCHASE_NOT_COMPLETED"}
                """.formatted(eventId, order, account.student(), account.course()), eventId);
        assertEquals("REVOKED", itemStatus(item));
    }
}
