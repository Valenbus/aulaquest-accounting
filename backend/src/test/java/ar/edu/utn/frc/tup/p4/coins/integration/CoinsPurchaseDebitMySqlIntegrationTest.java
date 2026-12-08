package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The purchase debit seen from the ledger, against real MySQL 8: the
 * confirmed hold, the DIRECT_PURCHASE_DEBIT entry and the BALANCE_DEBITED
 * event it writes to the outbox. The funds come from a real credit, so the
 * coins reconciliation can check them. The command itself is covered by
 * the hold tests; here it is only the way to start the purchase.
 */
// The flags are explicit: the test application.properties replaces the main
// one on the classpath, so the defaults of src/main do not apply to tests.
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.coins.reconciliation.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CoinsPurchaseDebitMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final String PRODUCER = "market-service";
    private static final String DIRECT = "DIRECT_PURCHASE";
    private static final String AUCTION = "AUCTION_BID";

    @Autowired
    private HoldEventListener listener;
    @Autowired
    private CoinsCreditService creditService;
    @Autowired
    private BalanceReconciliationService reconciliation;
    @Autowired
    private ObjectMapper mapper;

    private String student;
    private String course;
    private UUID accountId;

    @BeforeEach
    void openFundedAccount() {
        student = UUID.randomUUID().toString();
        course = UUID.randomUUID().toString();
        accountId = createAccount(student, course);
        String creditEvent = trackEvent(UUID.randomUUID().toString());
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                creditEvent, accountId, UUID.randomUUID().toString(), new BigDecimal("1000.00")));
    }

    @AfterEach
    void deleteHoldData() {
        // Runs before the base cleanup, which deletes the account.
        jdbcTemplate.update("DELETE FROM outbox_events WHERE partition_key = ?", partitionKey());
        jdbcTemplate.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
    }

    @Test
    @DisplayName("una compra directa publica BALANCE_DEBITED con todos sus campos y solo esos")
    void directPurchasePublishesTheCompleteBalanceDebited() throws Exception {
        String order = UUID.randomUUID().toString();

        String holdId = purchase(order, DIRECT, "100.00");

        Map<String, Object> entry = jdbcTemplate.queryForMap("SELECT id, amount, balance_after, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ? "
                + "AND movement_type = 'DIRECT_PURCHASE_DEBIT'", accountId.toString());
        List<Map<String, Object>> events = messagesOf("BALANCE_DEBITED");
        assertEquals(1, events.size());
        JsonNode payload = mapper.readTree((String) events.get(0).get("payload"));
        Set<String> keys = new TreeSet<>();
        payload.fieldNames().forEachRemaining(keys::add);
        assertAll(
                () -> assertEquals(Set.of("account_id", "student_id", "course_id", "ledger_entry_id", "amount",
                        "total_balance", "movement_type", "source_reference_id", "description",
                        "created_datetime"), keys),
                () -> assertEquals(accountId.toString(), payload.get("account_id").asText()),
                () -> assertEquals(student, payload.get("student_id").asText()),
                () -> assertEquals(course, payload.get("course_id").asText()),
                () -> assertEquals(entry.get("id").toString(), payload.get("ledger_entry_id").asText()),
                () -> assertEquals(0, new BigDecimal("-100.00").compareTo(payload.get("amount").decimalValue())),
                () -> assertEquals(0, new BigDecimal("-100.00").compareTo((BigDecimal) entry.get("amount"))),
                () -> assertEquals(0, ((BigDecimal) entry.get("balance_after"))
                        .compareTo(payload.get("total_balance").decimalValue())),
                () -> assertEquals(0, new BigDecimal("900.00").compareTo(payload.get("total_balance").decimalValue())),
                () -> assertEquals("DIRECT_PURCHASE_DEBIT", payload.get("movement_type").asText()),
                () -> assertEquals(order, payload.get("source_reference_id").asText()),
                () -> assertEquals("Coin hold " + holdId + " confirmed", payload.get("description").asText()),
                () -> assertTrue(payload.get("created_datetime").isTextual()),
                () -> assertDoesNotThrow(() -> Instant.parse(payload.get("created_datetime").asText())));
    }

    @Test
    @DisplayName("BALANCE_DEBITED sale una sola vez, en COINS_LEDGER, antes que HOLD_CONFIRMED")
    void balanceDebitedIsOneEventOfTheLedgerAggregateWrittenBeforeHoldConfirmed() {
        purchase(UUID.randomUUID().toString(), DIRECT, "100.00");

        List<Map<String, Object>> all = jdbcTemplate.queryForList("SELECT event_type, aggregate_type, "
                + "aggregate_id, partition_key FROM outbox_events WHERE partition_key = ? ORDER BY id",
                partitionKey());
        List<String> types = all.stream().map(row -> (String) row.get("event_type")).toList();
        Map<String, Object> debit = messagesOf("BALANCE_DEBITED").get(0);
        // The order is the one the code produces today: confirmHold writes the
        // ledger event inside, and the command processor writes the reply after.
        assertAll(
                () -> assertEquals(List.of("BALANCE_CREDITED", "HOLD_CREATED", "BALANCE_DEBITED",
                        "HOLD_CONFIRMED"), types),
                () -> assertEquals("COINS_LEDGER", debit.get("aggregate_type")),
                () -> assertEquals(accountId.toString(), debit.get("aggregate_id")),
                () -> assertEquals(student + ":" + course, debit.get("partition_key")));
    }

    @Test
    @DisplayName("dos compras seguidas encadenan el saldo, suman el total y concilian sin descuadre")
    void twoPurchasesChainTheBalanceAndReconcile() {
        purchase(UUID.randomUUID().toString(), DIRECT, "100.00");
        List<Map<String, Object>> afterFirst = ledgerSnapshot();
        assertEquals(2, afterFirst.size());

        purchase(UUID.randomUUID().toString(), DIRECT, "250.00");

        List<Map<String, Object>> debits = jdbcTemplate.queryForList("SELECT id, amount, balance_after "
                + "FROM coins_ledgers WHERE account_id = ? AND movement_type = 'DIRECT_PURCHASE_DEBIT' "
                + "ORDER BY balance_after DESC", accountId.toString());
        BigDecimal sum = jdbcTemplate.queryForObject("SELECT SUM(amount) FROM coins_ledgers "
                + "WHERE account_id = ?", BigDecimal.class, accountId.toString());
        List<Map<String, Object>> afterSecond = ledgerSnapshot();
        assertAll(
                () -> assertEquals(2, debits.size()),
                () -> assertEquals(0, new BigDecimal("900.00")
                        .compareTo((BigDecimal) debits.get(0).get("balance_after"))),
                () -> assertEquals(0, ((BigDecimal) debits.get(0).get("balance_after"))
                        .add((BigDecimal) debits.get(1).get("amount"))
                        .compareTo((BigDecimal) debits.get(1).get("balance_after"))),
                () -> assertNotEquals(debits.get(0).get("id"), debits.get(1).get("id")),
                () -> assertEquals(0, new BigDecimal("650.00").compareTo(sum)),
                () -> assertEquals(0, sum.compareTo(persistedBalance(accountId))),
                () -> assertTrue(reconciliation.reconcileAccount(accountId).isConsistent()),
                // The ledger is append-only: the earlier rows are exactly as they were.
                () -> assertEquals(3, afterSecond.size()),
                () -> assertTrue(afterSecond.containsAll(afterFirst)),
                () -> assertEquals(3, ledgerRows(accountId)));
    }

    @Test
    @DisplayName("una subasta ganada publica BALANCE_DEBITED de AUCTION_WIN_DEBIT (Mercado todavía no las usa)")
    void auctionWinDebitHasItsMovementTypeAndReference() throws Exception {
        String order = UUID.randomUUID().toString();

        purchase(order, AUCTION, "300.00");

        Map<String, Object> entry = jdbcTemplate.queryForMap("SELECT amount, balance_after, "
                + "movement_type, source_reference_id FROM coins_ledgers WHERE account_id = ? "
                + "AND movement_type <> 'CHALLENGE_CREDIT'", accountId.toString());
        JsonNode payload = mapper.readTree((String) messagesOf("BALANCE_DEBITED").get(0).get("payload"));
        assertAll(
                () -> assertEquals("AUCTION_WIN_DEBIT", entry.get("movement_type")),
                () -> assertEquals(order, entry.get("source_reference_id")),
                () -> assertEquals(0, new BigDecimal("-300.00").compareTo((BigDecimal) entry.get("amount"))),
                () -> assertEquals("AUCTION_WIN_DEBIT", payload.get("movement_type").asText()),
                () -> assertEquals(order, payload.get("source_reference_id").asText()),
                () -> assertEquals(0, new BigDecimal("700.00").compareTo(payload.get("total_balance").decimalValue())));
    }

    // ---------- helpers ----------

    private String partitionKey() {
        return student + ":" + course;
    }

    /** Creates the hold and confirms it through the commands; returns the hold id. */
    private String purchase(String order, String orderType, String amount) {
        String ttl = AUCTION.equals(orderType) ? ",\"ttl_seconds\":1800" : "";
        send("HOLD_CREATE_REQUESTED", "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course
                + "\",\"order_id\":\"" + order + "\",\"order_type\":\"" + orderType + "\",\"amount\":" + amount
                + ttl + "}");
        String holdId = jdbcTemplate.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? "
                + "AND order_id = ?", String.class, accountId.toString(), order);
        send("HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"" + holdId + "\"}");
        return holdId;
    }

    private void send(String eventType, String payload) {
        listener.onCommand(EventEnvelope.builder().eventId(trackEvent(UUID.randomUUID().toString()))
                .eventType(eventType).producer(PRODUCER).payload(payload).build());
    }

    private List<Map<String, Object>> messagesOf(String eventType) {
        return jdbcTemplate.queryForList("SELECT event_type, aggregate_type, aggregate_id, partition_key, "
                + "payload FROM outbox_events WHERE partition_key = ? AND event_type = ? ORDER BY id",
                partitionKey(), eventType);
    }

    private List<Map<String, Object>> ledgerSnapshot() {
        return jdbcTemplate.queryForList("SELECT * FROM coins_ledgers WHERE account_id = ? ORDER BY id",
                accountId.toString());
    }
}
