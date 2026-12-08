package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The four hold commands end to end against real MySQL 8: person 1's account lock, person 2's
 * real LedgerWriteServiceImpl and person 8's real idempotency (ON DUPLICATE KEY UPDATE) and outbox,
 * wired through persona 2's real coins adapters, and the real CommandReplyProcessor. No test doubles.
 * The expiration job is on to check a confirm that arrives after it.
 * DELETE is fixture-only: the application never deletes holds, ledger entries nor accounts.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        "app.holds.expiration.enabled=true"
})
class HoldCommandsMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String PRODUCER = "topic-09-marketplace";
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private HoldEventListener listener;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private CommandReplyProcessor commandReplies;
    @Autowired
    private CoinHoldExpirationScheduler expirationJob;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;
    @MockitoSpyBean
    private OutboxEventPort outbox;

    private final List<UUID> createdAccounts = new ArrayList<>();
    private final List<String> commandIds = new ArrayList<>();
    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void openAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("1000.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : commandIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        for (UUID account : createdAccounts) {
            jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        createdAccounts.clear();
        commandIds.clear();
    }

    @Test
    void auctionBidIsCreatedIncreasedAndConfirmedWithOneLedgerDebit() throws Exception {
        String order = UUID.randomUUID().toString();

        send("HOLD_CREATE_REQUESTED", createPayload(order, "AUCTION_BID", "300.00", 1800L));
        String holdId = holdIdOf(order);
        assertBalances("1000.00", "300.00");

        send("HOLD_INCREASE_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"new_total_amount\":450.00}");
        assertBalances("1000.00", "450.00");

        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");
        assertBalances("550.00", "0.00");
        assertEquals("COMMITTED", holdColumn(holdId, "status"));
        Map<String, Object> entry = jdbc.queryForMap("SELECT amount, balance_after, movement_type, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("-450.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals(0, new BigDecimal("550.00").compareTo((BigDecimal) entry.get("balance_after")));
        assertEquals("AUCTION_WIN_DEBIT", entry.get("movement_type"));
        assertEquals(order, entry.get("source_reference_id"));
        assertEquals(List.of("HOLD_CREATED", "HOLD_INCREASED", "HOLD_CONFIRMED"), holdEventsOf(holdId));
        JsonNode confirmed = lastPayload(holdId);
        assertEquals(0, new BigDecimal("450.00").compareTo(confirmed.get("amount").decimalValue()));
        assertEquals("AUCTION_BID", confirmed.get("order_type").asText());
    }

    // #453: a losing bid of an auction where losing bids pay keeps the same charge, with its own type
    // in the ledger, its audit mirror (the trigger fails if the ENUM lacks the value) and the event.
    @Test
    void aLosingBidConfirmedWithAuctionLostIsALosingBidDebit() throws Exception {
        String order = UUID.randomUUID().toString();

        send("HOLD_CREATE_REQUESTED", createPayload(order, "AUCTION_BID", "300.00", 1800L));
        String holdId = holdIdOf(order);
        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"settlement\":\"AUCTION_LOST\"}");

        assertBalances("700.00", "0.00");
        assertEquals("COMMITTED", holdColumn(holdId, "status"));
        Map<String, Object> entry = jdbc.queryForMap("SELECT id, amount, movement_type, source_reference_id "
                + "FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        assertEquals(0, new BigDecimal("-300.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals("AUCTION_LOSING_BID_DEBIT", entry.get("movement_type"));
        assertEquals(order, entry.get("source_reference_id"));
        assertEquals("AUCTION_LOSING_BID_DEBIT", jdbc.queryForObject(
                "SELECT movement_type FROM coins_ledgers_audit WHERE id = ?", String.class, entry.get("id")));
        assertEquals(List.of("HOLD_CREATED", "HOLD_CONFIRMED"), holdEventsOf(holdId));
    }

    // Legacy: casino feature removed. A new CASINO_BUY_IN is rejected like an unsupported order type:
    // nothing is held and no hold row is written.
    @Test
    void aNewCasinoBuyInIsRejectedAsInvalidOrderTypeAndHoldsNothing() throws Exception {
        String order = UUID.randomUUID().toString();

        send("HOLD_CREATE_REQUESTED", createPayload(order, "CASINO_BUY_IN", "120.00", null));

        assertEquals("INVALID_ORDER_TYPE", rejectionFor(order).get("reason").asText());
        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void anUnknownSettlementIsRejectedAndTheHoldStaysPending() throws Exception {
        String order = UUID.randomUUID().toString();

        send("HOLD_CREATE_REQUESTED", createPayload(order, "AUCTION_BID", "300.00", 1800L));
        String holdId = holdIdOf(order);
        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"settlement\":\"LOST\"}");

        assertBalances("1000.00", "300.00");
        assertEquals("PENDING", holdColumn(holdId, "status"));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertEquals("MALFORMED_COMMAND", rejectionFor(holdId).get("reason").asText());
    }

    @Test
    void anAiCreditsPurchaseKeepsItsOfferAndQuantityInTheHoldAndItsAuditMirror() {
        String order = UUID.randomUUID().toString();
        String payload = createPayload(order, "DIRECT_PURCHASE", "40.00", null)
                .replace("}", ",\"offer_id\":\"1234\",\"credits_quantity\":50}");

        send("HOLD_CREATE_REQUESTED", payload);
        String holdId = holdIdOf(order);
        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");

        assertEquals("1234", holdColumn(holdId, "offer_id"));
        assertEquals("50", holdColumn(holdId, "credits_quantity"));
        // Trigger de INSERT y de UPDATE (el confirm): las dos filas del espejo los llevan.
        List<Map<String, Object>> audit = jdbc.queryForList("SELECT offer_id, credits_quantity FROM "
                + "coin_holds_audit WHERE id = ? ORDER BY version", holdId);
        assertEquals(2, audit.size());
        audit.forEach(row -> {
            assertEquals("1234", row.get("offer_id"));
            assertEquals(50, ((Number) row.get("credits_quantity")).intValue());
        });
    }

    @Test
    void theCommandsRunWithTheProductionCommandReplyProcessor() {
        assertEquals(CommandReplyProcessor.class, AopUtils.getTargetClass(commandReplies));
    }

    @Test
    void outboxFailureRollsBackHoldAndIdempotencyThenRetrySucceedsOnce() {
        String order = UUID.randomUUID().toString();
        EventEnvelope command = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        transaction.executeWithoutResult(status -> doThrow(new IllegalStateException("outbox unavailable"))
                .when(outbox).append(any()));

        assertThrows(IllegalStateException.class, () -> listener.onCommand(command));

        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", order));
        assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", command.getEventId()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE partition_key = ? "
                + "AND event_type = 'HOLD_CREATED'", student + ":" + course));

        reset(outbox);
        listener.onCommand(command);
        listener.onCommand(command);

        assertBalances("1000.00", "100.00");
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE order_id = ?", order));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", command.getEventId()));
        assertEquals(1, count("SELECT COUNT(*) FROM outbox_events WHERE event_type = ? AND aggregate_id = ?",
                "HOLD_CREATED", holdIdOf(order)));
    }

    @Test
    void redeliveredCommandRearmsThePublishedReplyWithTheSameEventIdAndChangesNothingElse() {
        String order = UUID.randomUUID().toString();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        listener.onCommand(envelope);
        String holdId = holdIdOf(order);
        Map<String, Object> reply = replyRow(holdId);
        // Fixture only: the relay already published the reply.
        jdbc.update("UPDATE outbox_events SET published_at = CURRENT_TIMESTAMP(6) WHERE event_id = ?",
                reply.get("event_id"));
        Map<String, Object> holdBefore = holdRow(holdId);

        listener.onCommand(envelope);

        Map<String, Object> resent = replyRow(holdId);
        assertEquals(reply.get("event_id"), resent.get("event_id"));
        assertEquals(reply.get("payload"), resent.get("payload"));
        assertNull(resent.get("published_at"), "the resent reply is pending again for the relay");
        assertEquals(List.of("HOLD_CREATED"), holdEventsOf(holdId));
        assertNothingElseChanged(holdId, holdBefore);
    }

    @Test
    void redeliveredCommandReinsertsAPurgedReplyWithTheSameEventIdAndPayload() {
        String order = UUID.randomUUID().toString();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        listener.onCommand(envelope);
        String holdId = holdIdOf(order);
        Map<String, Object> reply = replyRow(holdId);
        // Fixture only: the outbox cleanup already purged the published reply.
        jdbc.update("DELETE FROM outbox_events WHERE event_id = ?", reply.get("event_id"));
        Map<String, Object> holdBefore = holdRow(holdId);

        listener.onCommand(envelope);

        Map<String, Object> resent = replyRow(holdId);
        assertEquals(reply.get("event_id"), resent.get("event_id"));
        assertEquals(reply.get("payload"), resent.get("payload"));
        assertNull(resent.get("published_at"));
        assertEquals(List.of("HOLD_CREATED"), holdEventsOf(holdId));
        assertNothingElseChanged(holdId, holdBefore);
    }

    /**
     * Inside a caller's transaction the rejection could not be independent of the failed
     * attempt (it would join a transaction already marked rollback-only), so the command is
     * refused before anything is written and the transport retries it.
     */
    @Test
    void aCommandInsideTheCallersTransactionIsRefusedBeforeWritingAnything() {
        String order = UUID.randomUUID().toString();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "AUCTION_BID", "1000.01", 60L));

        assertThrows(IllegalTransactionStateException.class, () ->
                transaction.executeWithoutResult(outer -> listener.onCommand(envelope)));

        assertEquals(0, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", envelope.getEventId()));
        assertEquals(0, count("SELECT COUNT(*) FROM outbox_events WHERE partition_key = ?", student + ":" + course));
        assertBalances("1000.00", "0.00");
    }

    @Test
    void insufficientBalanceIsATerminalRejectionThatChangesNothing() throws Exception {
        String order = UUID.randomUUID().toString();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "AUCTION_BID", "1000.01", 60L));

        listener.onCommand(envelope);

        assertBalances("1000.00", "0.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        JsonNode rejected = rejectionFor(order);
        assertEquals("INSUFFICIENT_BALANCE", rejected.get("reason").asText());
        assertEquals(envelope.getEventId(), rejected.get("correlation_id").asText());
        String saved = jdbc.queryForObject("SELECT result_payload FROM processed_events WHERE event_id = ?",
                String.class, envelope.getEventId());
        assertEquals("HOLD_REJECTED", mapper.readValue(saved, StoredCommandReply.class).eventType());
    }

    @Test
    void redeliveredRejectedCommandResendsTheSameRejectionAndChangesNothing() {
        String order = UUID.randomUUID().toString();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(order, "AUCTION_BID", "1000.01", 60L));
        listener.onCommand(envelope);

        assertRedeliveryResendsTheSameRejection(envelope, order);
    }

    /** A malformed command is answered through reject: its redelivery resends that answer too. */
    @Test
    void redeliveredMalformedCommandResendsTheSameRejectionAndChangesNothing() {
        String tooLong = "order-" + UUID.randomUUID() + "-" + UUID.randomUUID();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(tooLong, "AUCTION_BID", "10.00", 60L));
        listener.onCommand(envelope);

        assertRedeliveryResendsTheSameRejection(envelope, envelope.getEventId());
    }

    @Test
    void orderIdWithoutUuidFormatIsRejectedCleanlyInsteadOfFailingTheOutboxInsert() throws Exception {
        String tooLong = "order-" + UUID.randomUUID() + "-" + UUID.randomUUID();
        EventEnvelope envelope = envelope("HOLD_CREATE_REQUESTED",
                createPayload(tooLong, "AUCTION_BID", "10.00", 60L));

        assertDoesNotThrow(() -> listener.onCommand(envelope));

        JsonNode rejected = rejectionFor(envelope.getEventId());
        assertEquals("MALFORMED_COMMAND", rejected.get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", envelope.getEventId()));
        assertBalances("1000.00", "0.00");
    }

    @Test
    void releaseReturnsTheReserveAndASecondReleaseIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        String holdId = holdIdOf(order);

        send("HOLD_RELEASE_REQUESTED", releasePayload(holdId, "PURCHASE_NOT_COMPLETED"));
        assertBalances("1000.00", "0.00");
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertEquals("PURCHASE_NOT_COMPLETED", holdColumn(holdId, "release_reason"));

        send("HOLD_RELEASE_REQUESTED", releasePayload(holdId, "AUCTION_LOST"));
        assertEquals("PURCHASE_NOT_COMPLETED", holdColumn(holdId, "release_reason"));
        assertEquals(List.of("HOLD_CREATED", "HOLD_RELEASED", "HOLD_REJECTED"), holdEventsOf(holdId));
        assertEquals("INVALID_HOLD_STATE", lastPayload(holdId).get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void aReleasedOrderCannotGetASecondHold() throws Exception {
        String order = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        send("HOLD_RELEASE_REQUESTED", releasePayload(holdIdOf(order), "PURCHASE_NOT_COMPLETED"));

        send("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00", null));

        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals("HOLD_ALREADY_EXISTS", rejectionFor(order).get("reason").asText());
        assertBalances("1000.00", "0.00");
    }

    // tpi-accounting#308: the column takes the three collective reasons (migration V20261019041616).
    @ParameterizedTest
    @ValueSource(strings = {"COLLECTIVE_GOAL_NOT_REACHED", "COLLECTIVE_CANCELLED", "COLLECTIVE_LATE_CONTRIBUTION"})
    void aCollectiveContributionIsReleasedWithEachReasonOfTheGoal(String reason) throws Exception {
        String order = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(order, "COLLECTIVE_PURCHASE", "100.00", 1800L));
        String holdId = holdIdOf(order);

        send("HOLD_RELEASE_REQUESTED", releasePayload(holdId, reason));

        assertBalances("1000.00", "0.00");
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertEquals(reason, holdColumn(holdId, "release_reason"));
        assertEquals(reason, lastPayload(holdId).get("release_reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    // A withdrawn bid gives the coins back and the bidder cannot bid again in that auction
    // (tpi-market#200): the auction id is still the order, and an order keeps one hold for good.
    @Test
    void aWithdrawnBidReturnsTheCoinsAndCannotBeMadeAgain() throws Exception {
        String auction = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(auction, "AUCTION_BID", "300.00", 1800L));
        String holdId = holdIdOf(auction);

        send("HOLD_RELEASE_REQUESTED", releasePayload(holdId, "AUCTION_BID_WITHDRAWN"));
        assertBalances("1000.00", "0.00");
        assertEquals("AUCTION_BID_WITHDRAWN", holdColumn(holdId, "release_reason"));

        send("HOLD_CREATE_REQUESTED", createPayload(auction, "AUCTION_BID", "350.00", 1800L));
        assertEquals("HOLD_ALREADY_EXISTS", rejectionFor(auction).get("reason").asText());
        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertBalances("1000.00", "0.00");

        send("HOLD_INCREASE_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"new_total_amount\":400.00}");
        assertEquals("INVALID_HOLD_STATE", lastPayload(holdId).get("reason").asText());
        assertBalances("1000.00", "0.00");
    }

    @Test
    void negativeBalanceOnConfirmRollsBackEverythingAndLeavesTheHoldPending() throws Exception {
        String order = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        String holdId = holdIdOf(order);
        // Inconsistent state forced only by the fixture: the total no longer covers the reserve.
        jdbc.update("UPDATE student_accounts SET total_balance = 50.00 WHERE id = ?", accountId.toString());

        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");

        assertBalances("50.00", "100.00");
        assertEquals("PENDING", holdColumn(holdId, "status"));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertEquals(List.of("HOLD_CREATED", "HOLD_REJECTED"), holdEventsOf(holdId));
        assertEquals("INSUFFICIENT_BALANCE", lastPayload(holdId).get("reason").asText());
    }

    @Test
    void aConfirmAfterTheExpirationJobIsRejectedWithInvalidHoldState() throws Exception {
        String order = UUID.randomUUID().toString();
        send("HOLD_CREATE_REQUESTED", createPayload(order, "DIRECT_PURCHASE", "100.00", null));
        String holdId = holdIdOf(order);
        // The TTL (300 s) is forced to have passed only by the fixture, so the test does not wait for it.
        jdbc.update("UPDATE coin_holds SET expires_at = expires_at - INTERVAL 1 HOUR WHERE id = ?", holdId);
        expirationJob.expireDueHolds();

        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");

        assertBalances("1000.00", "0.00");
        assertEquals("RELEASED", holdColumn(holdId, "status"));
        assertEquals("TTL_EXPIRED", holdColumn(holdId, "release_reason"));
        assertEquals(List.of("HOLD_CREATED", "HOLD_EXPIRED", "HOLD_REJECTED"), holdEventsOf(holdId));
        assertEquals("INVALID_HOLD_STATE", lastPayload(holdId).get("reason").asText());
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }

    @Test
    void missingAccountIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();
        String otherCourse = UUID.randomUUID().toString();
        course = otherCourse;

        send("HOLD_CREATE_REQUESTED", "{\"student_id\":\"" + student + "\",\"course_id\":\"" + otherCourse
                + "\",\"order_id\":\"" + order + "\",\"order_type\":\"DIRECT_PURCHASE\",\"amount\":10.00}");

        assertEquals("ACCOUNT_NOT_FOUND", rejectionFor(order).get("reason").asText());
    }

    // ---------- helpers ----------

    private void send(String eventType, String payload) {
        listener.onCommand(envelope(eventType, payload));
    }

    private EventEnvelope envelope(String eventType, String payload) {
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        return EventEnvelope.builder().eventId(eventId).eventType(eventType).producer(PRODUCER)
                .payload(payload).build();
    }

    private String createPayload(String order, String type, String amount, Long ttl) {
        return "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\"" + order
                + "\",\"order_type\":\"" + type + "\",\"amount\":" + amount
                + (ttl == null ? "" : ",\"ttl_seconds\":" + ttl) + "}";
    }

    private static String releasePayload(String holdId, String reason) {
        return "{\"hold_id\":\"" + holdId + "\",\"release_reason\":\"" + reason + "\"}";
    }

    private void assertBalances(String total, String reserved) {
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT total_balance, reserved_balance FROM student_accounts WHERE id = ?", accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo((BigDecimal) row.get("total_balance")), "total_balance");
        assertEquals(0, new BigDecimal(reserved).compareTo((BigDecimal) row.get("reserved_balance")),
                "reserved_balance");
    }

    private String holdIdOf(String order) {
        return jdbc.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?",
                String.class, accountId.toString(), order);
    }

    private String holdColumn(String holdId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM coin_holds WHERE id = ?", String.class, holdId);
    }

    private List<String> holdEventsOf(String holdId) {
        return jdbc.queryForList("SELECT event_type FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' "
                + "AND aggregate_id = ? ORDER BY id", String.class, holdId);
    }

    private JsonNode lastPayload(String aggregateId) throws Exception {
        List<String> payloads = jdbc.queryForList("SELECT payload FROM outbox_events WHERE aggregate_type = "
                + "'COIN_HOLD' AND aggregate_id = ? ORDER BY id DESC", String.class, aggregateId);
        assertTrue(!payloads.isEmpty(), "no outbox row for " + aggregateId);
        return mapper.readTree(payloads.get(0));
    }

    private JsonNode rejectionFor(String aggregateId) throws Exception {
        String payload = jdbc.queryForObject("SELECT payload FROM outbox_events WHERE aggregate_type = 'COIN_HOLD' "
                + "AND event_type = 'HOLD_REJECTED' AND aggregate_id = ?", String.class, aggregateId);
        return mapper.readTree(payload);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Map<String, Object> replyRow(String holdId) {
        return jdbc.queryForMap("SELECT event_id, payload, published_at FROM outbox_events "
                + "WHERE aggregate_type = 'COIN_HOLD' AND aggregate_id = ?", holdId);
    }

    private Map<String, Object> holdRow(String holdId) {
        return jdbc.queryForMap("SELECT status, amount, release_reason, last_updated_datetime FROM coin_holds "
                + "WHERE id = ?", holdId);
    }

    /**
     * Redelivers a command that was answered with HOLD_REJECTED: the same outbox row is rearmed
     * with its eventId and payload, and no hold, reserve or ledger entry appears.
     */
    private void assertRedeliveryResendsTheSameRejection(EventEnvelope envelope, String aggregateId) {
        Map<String, Object> rejection = rejectionRow(aggregateId);
        // Fixture only: the relay already published the rejection.
        jdbc.update("UPDATE outbox_events SET published_at = CURRENT_TIMESTAMP(6) WHERE event_id = ?",
                rejection.get("event_id"));

        listener.onCommand(envelope);

        Map<String, Object> resent = rejectionRow(aggregateId);
        assertEquals(rejection.get("event_id"), resent.get("event_id"));
        assertEquals(rejection.get("payload"), resent.get("payload"));
        assertNull(resent.get("published_at"), "the resent rejection is pending again for the relay");
        assertEquals(1, count("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", envelope.getEventId()));
        assertEquals(0, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
        assertBalances("1000.00", "0.00");
    }

    /** The only HOLD_REJECTED row of the aggregate: queryForMap fails if a second one appears. */
    private Map<String, Object> rejectionRow(String aggregateId) {
        return jdbc.queryForMap("SELECT event_id, payload, published_at FROM outbox_events "
                + "WHERE aggregate_type = 'COIN_HOLD' AND event_type = 'HOLD_REJECTED' AND aggregate_id = ?",
                aggregateId);
    }

    /** A resend touches only the outbox row: the hold, the balances and the ledger stay as they were. */
    private void assertNothingElseChanged(String holdId, Map<String, Object> holdBefore) {
        assertEquals(holdBefore, holdRow(holdId));
        assertBalances("1000.00", "100.00");
        assertEquals(0, count("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?", accountId.toString()));
    }
}
