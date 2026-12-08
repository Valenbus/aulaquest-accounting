package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coins.PurchaseRefundCommand;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.listeners.coins.PurchaseRefundInboundHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.PurchaseRefundProcessor;
import io.micrometer.core.instrument.MeterRegistry;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor.Outcome;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.DecimalNode;
import com.fasterxml.jackson.databind.node.TextNode;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The refund of a purchase confirmed without delivery (#435) against real MySQL 8, with the flag
 * on. Only this test proves that the SERVICE role reaches the ENUM of coins_ledgers and of its
 * audit mirror (H2 has neither), and that the context starts with the flag on.
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.coins.purchase-refund.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class PurchaseRefundMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String MARKET = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String COMMAND = "PURCHASE_REFUND_REQUESTED";
    private static final String OFFER = "market-offer:7";
    private static final long AUCTION_TTL_SECONDS = 3600;

    @Autowired
    private ApplicationContext context;

    @Autowired
    private PurchaseRefundProcessor processor;

    @Autowired
    private HoldTransactionService holds;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private MeterRegistry meters;

    private final List<String> commandIds = new ArrayList<>();
    private String course;
    private String student;
    private UUID accountId;

    @BeforeEach
    void newAccount() {
        course = UUID.randomUUID().toString();
        student = UUID.randomUUID().toString();
        accountId = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal("100.00"));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
    }

    @AfterEach
    void deleteCreatedData() {
        commandIds.forEach(id -> jdbc.update("DELETE FROM processed_events WHERE event_id = ?", id));
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course + "%");
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NOT NULL",
                accountId.toString());
        LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        commandIds.clear();
    }

    @Test
    @DisplayName("el contexto arranca con el flag de devolucion prendido")
    void theContextStartsWithTheFlagOn() {
        assertEquals(1, context.getBeansOfType(PurchaseRefundInboundHandler.class).size(),
                "the handler that receives the command from Market is wired");
    }

    @Test
    @DisplayName("una compra directa confirmada se devuelve con un COINS_REVERSAL de SERVICE")
    void aConfirmedDirectPurchaseIsRefundedByTheService() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        assertBalance("70.00");

        assertEquals(Outcome.APPLIED, refund(hold, "30.00"));

        assertBalance("100.00");
        Map<String, Object> reversal = reversal();
        assertEquals(0, new BigDecimal("30.00").compareTo((BigDecimal) reversal.get("amount")));
        assertEquals("SERVICE", reversal.get("performed_by_actor_role"));
        assertEquals(SystemActor.systemUserId(), reversal.get("performed_by_actor_id"));
        assertEquals(hold.getOrderId(), reversal.get("source_reference_id"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers_audit "
                + "WHERE id = ? AND performed_by_actor_role = 'SERVICE'", Integer.class, reversal.get("id")),
                "the audit mirror accepts the new role");
        JsonNode reply = reply("PURCHASE_REFUNDED");
        assertEquals(reversal.get("id"), reply.get("reversal_entry_id").asText());
        assertEquals(debitId(), reply.get("original_entry_id").asText());
        assertEquals(hold.getId().toString(), reply.get("hold_id").asText());
    }

    @Test
    @DisplayName("otro event_id para una orden ya devuelta responde la misma devolucion sin escribir otra")
    void anOrderRefundedBeforeGetsTheSameRefundAgain() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        refund(hold, "30.00");
        String first = reply("PURCHASE_REFUNDED").get("reversal_entry_id").asText();

        assertEquals(Outcome.APPLIED, refund(hold, "30.00"));

        assertBalance("100.00");
        assertEquals(1, reversals(), "one reversal only");
        assertEquals(2, replies("PURCHASE_REFUNDED"));
        List<String> payloads = jdbc.queryForList("SELECT payload FROM outbox_events WHERE event_type = ? "
                + "AND aggregate_id = ? ORDER BY id", String.class, "PURCHASE_REFUNDED", hold.getId().toString());
        assertEquals(first, read(payloads.get(1)).get("reversal_entry_id").asText());
    }

    @Test
    @DisplayName("el mismo event_id reenvia la respuesta guardada")
    void theSameEventIdResendsTheSavedReply() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        PurchaseRefundCommand command = command(hold, "30.00");
        processor.process(command);

        assertEquals(Outcome.RESENT, processor.process(command));

        assertEquals(1, reversals());
        assertBalance("100.00");
    }

    @Test
    @DisplayName("cada respuesta cuenta una vez en su serie de la metrica")
    void eachAnswerIsCountedAndAudited() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        double refunded = count("refunded", "none");
        double again = count("already_refunded", "none");
        double mismatch = count("rejected", "amount_mismatch");

        refund(hold, "30.00");
        refund(hold, "30.00");
        refund(hold, "1.00");

        assertEquals(refunded + 1, count("refunded", "none"));
        assertEquals(again + 1, count("already_refunded", "none"));
        assertEquals(mismatch + 1, count("rejected", "amount_mismatch"));
    }

    @Test
    @DisplayName("una subasta ganada se devuelve revirtiendo el AUCTION_WIN_DEBIT")
    void aWonAuctionIsRefunded() {
        CoinHoldEntity hold = charged(HoldOrderType.AUCTION_BID, "40.00", OFFER);

        assertEquals(Outcome.APPLIED, refund(hold, "40.00"));

        assertBalance("100.00");
        assertEquals(1, reversals());
    }

    @Test
    @DisplayName("un hold sin offer_id no es una compra de creditos de IA: HOLD_NOT_REFUNDABLE")
    void aHoldWithoutOfferIsNotRefundable() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", null);

        assertEquals(Outcome.REJECTED, refund(hold, "30.00"));

        assertRejectedWith("HOLD_NOT_REFUNDABLE");
    }

    @Test
    @DisplayName("un hold PENDING no se cobro: HOLD_NOT_COMMITTED")
    void aPendingHoldIsNotCommitted() {
        CoinHoldEntity hold = transaction.execute(status -> holds.createHold(student, course,
                UUID.randomUUID().toString(), HoldOrderType.DIRECT_PURCHASE, new BigDecimal("30.00"), null,
                new HoldPurchaseReference(OFFER, 10)));

        assertEquals(Outcome.REJECTED, refund(hold, "30.00"));

        assertRejectedWith("HOLD_NOT_COMMITTED");
        assertEquals(0, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ?",
                Integer.class, accountId.toString()));
    }

    @Test
    @DisplayName("un monto distinto del debito: AMOUNT_MISMATCH")
    void anotherAmountIsAMismatch() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);

        assertEquals(Outcome.REJECTED, refund(hold, "29.99"));

        assertRejectedWith("AMOUNT_MISMATCH");
    }

    @Test
    @DisplayName("un pedido que agoto los reintentos se contesta TECHNICAL_FAILURE sin devolver nada")
    void aCommandOutOfRetriesIsRejectedAsATechnicalFailure() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);

        assertEquals(Outcome.REJECTED, processor.rejectAfterRetries(command(hold, "30.00")));

        assertRejectedWith("TECHNICAL_FAILURE");
        assertBalance("70.00");
    }

    @Test
    @DisplayName("si un intento ya habia confirmado, agotar los reintentos reenvia la devolucion guardada")
    void aCommandOutOfRetriesThatCommittedResendsItsRefund() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        PurchaseRefundCommand command = command(hold, "30.00");
        processor.process(command);

        assertEquals(Outcome.RESENT, processor.rejectAfterRetries(command));

        assertEquals(0, replies("PURCHASE_REFUND_REJECTED"));
        assertEquals(1, reversals());
        assertBalance("100.00");
    }

    @Test
    @DisplayName("regla provisoria: una cuenta inactiva no recibe la devolucion (ACCOUNT_INACTIVE)")
    void anInactiveAccountGetsNoRefund() {
        CoinHoldEntity hold = charged(HoldOrderType.DIRECT_PURCHASE, "30.00", OFFER);
        // Fixture only: the account is deactivated after the charge.
        jdbc.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?", accountId.toString());

        assertEquals(Outcome.REJECTED, refund(hold, "30.00"));

        assertRejectedWith("ACCOUNT_INACTIVE");
        assertBalance("70.00");
    }

    // ---------- helpers ----------

    /** A hold created, with or without offer_id, and confirmed: the debit is in the ledger. */
    private CoinHoldEntity charged(HoldOrderType orderType, String amount, String offerId) {
        Long ttl = orderType == HoldOrderType.AUCTION_BID ? AUCTION_TTL_SECONDS : null;
        String order = UUID.randomUUID().toString();
        CoinHoldEntity hold = transaction.execute(status -> offerId == null
                ? holds.createHold(student, course, order, orderType, new BigDecimal(amount), ttl)
                : holds.createHold(student, course, order, orderType, new BigDecimal(amount), ttl,
                        new HoldPurchaseReference(offerId, 10)));
        return transaction.execute(status -> holds.confirmHold(hold.getId()));
    }

    private double count(String result, String reason) {
        return meters.get(PurchaseRefundMetrics.PURCHASE_REFUND).tag("result", result).tag("reason", reason)
                .counter().count();
    }

    private Outcome refund(CoinHoldEntity hold, String amount) {
        return processor.process(command(hold, amount));
    }

    private PurchaseRefundCommand command(CoinHoldEntity hold, String amount) {
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        return new PurchaseRefundCommand(eventId, COMMAND, MARKET, UUID.fromString(hold.getOrderId()), hold.getId(),
                student, course, new DecimalNode(new BigDecimal(amount)), new TextNode("LLM closed the order"),
                new TextNode("CLOSED_UNDELIVERED"));
    }

    private void assertRejectedWith(String reason) {
        assertEquals(reason, reply("PURCHASE_REFUND_REJECTED").get("reason").asText());
        assertEquals(0, reversals(), "nothing written");
        assertEquals(0, replies("PURCHASE_REFUNDED"));
    }

    private void assertBalance(String total) {
        BigDecimal actual = jdbc.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo(actual), "total balance");
    }

    private Map<String, Object> reversal() {
        return jdbc.queryForMap("SELECT id, amount, performed_by_actor_role, performed_by_actor_id, "
                + "source_reference_id FROM coins_ledgers WHERE account_id = ? AND movement_type = 'COINS_REVERSAL'",
                accountId.toString());
    }

    private String debitId() {
        return jdbc.queryForObject("SELECT id FROM coins_ledgers WHERE account_id = ? "
                + "AND movement_type <> 'COINS_REVERSAL'", String.class, accountId.toString());
    }

    private int reversals() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ? "
                + "AND movement_type = 'COINS_REVERSAL'", Integer.class, accountId.toString());
    }

    private int replies(String eventType) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = ? AND partition_key = ?",
                Integer.class, eventType, student + ":" + course);
    }

    private JsonNode reply(String eventType) {
        assertEquals(1, replies(eventType), "one " + eventType);
        return read(jdbc.queryForObject("SELECT payload FROM outbox_events WHERE event_type = ? "
                + "AND partition_key = ?", String.class, eventType, student + ":" + course));
    }

    private JsonNode read(String payload) {
        try {
            JsonNode node = mapper.readTree(payload);
            assertNull(node.get("description"), "the free-text reason never travels in a reply");
            return node;
        } catch (java.io.IOException unreadable) {
            throw new AssertionError(unreadable);
        }
    }
}
