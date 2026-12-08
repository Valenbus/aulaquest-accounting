package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * A second defense, against real MySQL and through the listener, for the hold rules that only one
 * unit test caught when the code was broken on purpose (HU136, mutations 6, 11, 14, 15 and 16 of
 * coin-holds-reference.md, section 7). Each case checks the reply Market gets and that nothing
 * else moved: hold, balances, ledger and expiration.
 */
class CoinHoldSingleDefenseMySqlIntegrationTest extends AbstractCoinHoldLoadMySqlTest {

    private static final long DAY = 86_400;

    @Test
    @DisplayName("mutacion 6: un aporte de una meta no se confirma suelto y no se debita nada")
    void aCollectiveContributionCannotBeConfirmedOnItsOwn() {
        Account account = account("100.00");
        UUID contribution = createdHold(account, HoldOrderType.COLLECTIVE_PURCHASE, "30.00");

        String eventId = confirm(contribution);

        assertEquals("INVALID_ORDER_TYPE", rejectionReason(eventId));
        assertEquals("PENDING", holdStatus(contribution));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", account.id().toString()));
        assertEquals(0, amount("100.00").compareTo(balance(account, "total_balance")));
        assertEquals(0, amount("30.00").compareTo(balance(account, "reserved_balance")));
    }

    @ParameterizedTest
    @ValueSource(strings = {"TTL_EXPIRED", "ACCOUNT_DEACTIVATED"})
    @DisplayName("mutacion 11: Mercado no puede liberar con un motivo que es de Accounting")
    void marketCannotReleaseWithAReasonThatBelongsToAccounting(String reason) {
        Account account = account("100.00");
        UUID hold = createdHold(account, HoldOrderType.DIRECT_PURCHASE, "40.00");

        String eventId = release(hold, reason);

        assertEquals("MALFORMED_COMMAND", rejectionReason(eventId));
        assertEquals("PENDING", holdStatus(hold));
        assertEquals(0, amount("40.00").compareTo(balance(account, "reserved_balance")));
    }

    @Test
    @DisplayName("mutacion 14: una extension que acortaria un hold rechaza la orden entera")
    void anExtensionThatWouldShortenAHoldRejectsTheWholeOrder() {
        String order = UUID.randomUUID().toString();
        Account first = account("100.00");
        Account second = account("100.00");
        create(first, order, HoldOrderType.AUCTION_BID, "10.00");
        create(second, order, HoldOrderType.AUCTION_BID, "20.00");
        List<Instant> before = expirationsOf(order);

        // The bids expire in an hour: half an hour from now would shorten both.
        String eventId = extend(order, Instant.now().plusSeconds(LONG_TTL_SECONDS / 2));

        assertEquals("INVALID_TTL", rejectionReason(eventId));
        assertEquals(before, expirationsOf(order), "no hold changed");
    }

    @Test
    @DisplayName("mutacion 15: la extension deja afuera la compra directa de la misma orden")
    void anExtensionLeavesADirectPurchaseOfTheSameOrderOut() {
        String order = UUID.randomUUID().toString();
        Account buyer = account("100.00");
        Account bidder = account("100.00");
        create(buyer, order, HoldOrderType.DIRECT_PURCHASE, "10.00");
        create(bidder, order, HoldOrderType.AUCTION_BID, "20.00");
        UUID direct = holdOf(buyer, order);
        UUID bid = holdOf(bidder, order);
        Instant directBefore = expiresAt(direct);
        Instant bidBefore = expiresAt(bid);

        String eventId = extend(order, Instant.now().plusSeconds(2 * DAY));

        assertEquals("HOLDS_EXPIRY_EXTENDED", replyTo(eventId));
        assertEquals(List.of(bid.toString()), extendedHoldIds(eventId), "only the bid is extended");
        assertNotEquals(bidBefore, expiresAt(bid), "the bid got the new expiration");
        assertEquals(directBefore, expiresAt(direct), "Accounting decides the TTL of a direct purchase");
    }

    @Test
    @DisplayName("mutacion 16: una subasta no se extiende mas alla de 16 dias aunque una meta pueda llegar a 63")
    void anAuctionCannotBeExtendedBeyondItsOwnCap() {
        String auction = UUID.randomUUID().toString();
        String goal = UUID.randomUUID().toString();
        Account account = account("100.00");
        create(account, auction, HoldOrderType.AUCTION_BID, "10.00");
        create(account, goal, HoldOrderType.COLLECTIVE_PURCHASE, "10.00");
        UUID bid = holdOf(account, auction);
        UUID contribution = holdOf(account, goal);
        Instant bidBefore = expiresAt(bid);
        Instant contributionBefore = expiresAt(contribution);
        Instant twentyDays = Instant.now().plusSeconds(20 * DAY);

        String rejected = extend(auction, twentyDays);
        String accepted = extend(goal, twentyDays);

        assertEquals("INVALID_TTL", rejectionReason(rejected));
        assertEquals(bidBefore, expiresAt(bid), "the bid keeps its expiration");
        assertEquals("HOLDS_EXPIRY_EXTENDED", replyTo(accepted), "20 days is within the cap of a goal");
        assertNotEquals(contributionBefore, expiresAt(contribution), "the contribution got the new expiration");
    }

    private String extend(String order, Instant newExpiresAt) {
        return send("HOLD_EXPIRY_EXTEND_REQUESTED", "{\"order_id\":\"" + order + "\",\"course_id\":\"" + course
                + "\",\"new_expires_at\":\"" + newExpiresAt + "\"}");
    }

    private Instant expiresAt(UUID holdId) {
        return jdbc.queryForObject("SELECT expires_at FROM coin_holds WHERE id = ?", Timestamp.class,
                holdId.toString()).toInstant();
    }

    private List<Instant> expirationsOf(String order) {
        return jdbc.queryForList("SELECT expires_at FROM coin_holds WHERE order_id = ? ORDER BY id", Timestamp.class,
                order).stream().map(Timestamp::toInstant).toList();
    }

    private List<String> extendedHoldIds(String eventId) {
        return jdbc.queryForList("SELECT JSON_UNQUOTE(ids.id) FROM outbox_events, JSON_TABLE(payload, "
                + "'$.extended_hold_ids[*]' COLUMNS (id JSON PATH '$')) ids WHERE event_type = 'HOLDS_EXPIRY_EXTENDED' "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) = ?", String.class, eventId);
    }
}
