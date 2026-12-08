package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.RejectedInboundEventException;
import ar.edu.utn.frc.tup.p4.listeners.coins.ChestCoinPrizeInboundHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.ChestCoinPrizeMetrics;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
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
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The coins prize of a chest bought in Market's store (#419) against real MySQL 8, through the
 * listener's handler. Only this test proves that CHEST_COIN_PRIZE_CREDIT reaches the ENUM of
 * coins_ledgers and of its audit mirror, and that uq_coins_ledgers_chest_coin_prize holds one prize
 * per account and order (H2 has neither).
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.coins.chest-coin-prize.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class ChestCoinPrizeMySqlIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String MARKET = "market-service";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String EVENT_TYPE = "CHEST_REWARD_CREDIT";
    private static final String PRIZE = "CHEST_COIN_PRIZE_CREDIT";

    @Autowired
    private ChestCoinPrizeInboundHandler handler;

    @Autowired
    private HoldTransactionService holds;

    @Autowired
    private AccountAccessService accounts;

    @Autowired
    private LedgerWriteService ledgerWriter;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private ObjectMapper mapper;

    @Autowired
    private MeterRegistry meters;

    private final List<String> eventIds = new ArrayList<>();
    /** Orders of audit lines without an account (ACCOUNT_NOT_FOUND). */
    private final List<String> orphanReferences = new ArrayList<>();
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
        eventIds.forEach(id -> jdbc.update("DELETE FROM processed_events WHERE event_id = ?", id));
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course + "%");
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        jdbc.update("DELETE FROM audit_entries WHERE account_id = ?", accountId.toString());
        orphanReferences.forEach(order -> jdbc.update("DELETE FROM audit_entries WHERE reference = ?", order));
        orphanReferences.clear();
        LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        eventIds.clear();
    }

    @Test
    @DisplayName("el premio del cofre acredita las monedas con CHEST_COIN_PRIZE_CREDIT y publica BALANCE_CREDITED")
    void thePrizeIsCreditedAndPublished() {
        String order = chargedChest("30.00");
        double applied = count("applied", "none");

        handler.handle(prize(order, 150));

        assertBalance("220.00");
        Map<String, Object> entry = prizeEntry();
        assertEquals(0, new BigDecimal("150.00").compareTo((BigDecimal) entry.get("amount")));
        assertEquals(0, new BigDecimal("220.00").compareTo((BigDecimal) entry.get("balance_after")));
        assertEquals(order, entry.get("source_reference_id"));
        assertEquals(1, jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers_audit WHERE id = ? "
                + "AND movement_type = ?", Integer.class, entry.get("id"), PRIZE),
                "the audit mirror accepts the new movement type");
        JsonNode event = balanceCredited();
        assertEquals(PRIZE, event.get("movement_type").asText());
        assertEquals(order, event.get("source_reference_id").asText());
        assertEquals(1, auditLines("SUCCESS"));
        assertEquals(applied + 1, count("applied", "none"));
    }

    @Test
    @DisplayName("el mismo event_id dos veces acredita una sola vez")
    void theSameEventIdCreditsOnce() {
        String order = chargedChest("30.00");
        InboundEvent event = prize(order, 150);

        handler.handle(event);
        handler.handle(event);

        assertBalance("220.00");
        assertEquals(1, prizes());
    }

    @Test
    @DisplayName("otro event_id de la misma orden no acredita de nuevo: queda procesado sin asiento")
    void anotherEventOfTheSameOrderDoesNotCreditAgain() {
        String order = chargedChest("30.00");
        handler.handle(prize(order, 150));
        double already = count("already_applied", "none");

        handler.handle(prize(order, 150));

        assertBalance("220.00");
        assertEquals(1, prizes());
        assertEquals(1, balanceCreditedCount());
        assertEquals(already + 1, count("already_applied", "none"));
    }

    @Test
    @DisplayName("una cuenta dada de baja despues del cobro va al DLT con ACCOUNT_INACTIVE, sin escribir nada")
    void anInactiveAccountIsRejected() {
        String order = chargedChest("30.00");
        // Fixture only: the account is closed between the chest charge and the prize.
        jdbc.update("UPDATE student_accounts SET is_active = FALSE WHERE id = ?", accountId.toString());

        assertRejected(prize(order, 150), "ACCOUNT_INACTIVE");
        assertBalance("70.00");
    }

    @Test
    @DisplayName("una orden que no cobro nada en la cuenta va al DLT con PURCHASE_NOT_FOUND")
    void anOrderWithoutAChargeIsRejected() {
        assertRejected(prize(UUID.randomUUID().toString(), 150), "PURCHASE_NOT_FOUND");
        assertBalance("100.00");
    }

    @Test
    @DisplayName("un alumno sin cuenta en la cohorte va al DLT con ACCOUNT_NOT_FOUND")
    void aStudentWithoutAccountIsRejected() {
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        String order = UUID.randomUUID().toString();
        orphanReferences.add(order);
        InboundEvent event = event(eventId, UUID.randomUUID().toString(), order, 150);
        double rejected = count("rejected", "account_not_found");

        RejectedInboundEventException failure = assertThrows(RejectedInboundEventException.class,
                () -> handler.handle(event));

        assertEquals("ACCOUNT_NOT_FOUND", failure.getRejection());
        assertEquals(0, processed(eventId), "the event_id stays free");
        assertEquals(rejected + 1, count("rejected", "account_not_found"));
    }

    @Test
    @DisplayName("la base acepta un solo premio por cuenta y orden")
    void theDatabaseHoldsOnePrizePerAccountAndOrder() {
        String order = chargedChest("30.00");
        transaction.executeWithoutResult(status -> ledgerWriter.recordEntry(draft(order, "200.00")));

        assertThrows(DataIntegrityViolationException.class,
                () -> transaction.executeWithoutResult(status -> ledgerWriter.recordEntry(draft(order, "300.00"))));
    }

    private void assertRejected(InboundEvent event, String reason) {
        double rejected = count("rejected", reason.toLowerCase(java.util.Locale.ROOT));

        RejectedInboundEventException failure = assertThrows(RejectedInboundEventException.class,
                () -> handler.handle(event));

        assertEquals(reason, failure.getRejection());
        assertEquals(0, prizes(), "nothing written");
        assertEquals(0, balanceCreditedCount());
        assertEquals(0, processed(event.eventId()), "the event_id stays free, so the DLT can be reprocessed");
        assertEquals(1, auditLines("REJECTED"));
        assertEquals(rejected + 1, count("rejected", reason.toLowerCase(java.util.Locale.ROOT)));
    }

    private String chargedChest(String price) {
        String order = UUID.randomUUID().toString();
        CoinHoldEntity hold = transaction.execute(status -> holds.createHold(student, course, order,
                HoldOrderType.DIRECT_PURCHASE, new BigDecimal(price), null));
        transaction.execute(status -> holds.confirmHold(hold.getId()));
        return order;
    }

    private InboundEvent prize(String order, int amount) {
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        return event(eventId, student, order, amount);
    }

    private InboundEvent event(String eventId, String studentId, String order, int amount) {
        try {
            return new InboundEvent("market.events", course, eventId, EVENT_TYPE, MARKET, "2026-11-08T10:00:00Z",
                    mapper.readTree("{\"student_id\":\"" + studentId + "\",\"course_id\":\"" + course
                            + "\",\"order_id\":\"" + order + "\",\"amount\":" + amount + "}"));
        } catch (java.io.IOException unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    private LedgerEntryDraft draft(String order, String balanceAfter) {
        return new LedgerEntryDraft(UUID.randomUUID(), accountId, new BigDecimal("100.00"),
                new BigDecimal(balanceAfter), CoinMovementType.CHEST_COIN_PRIZE_CREDIT, order, null, null, null,
                null, SystemActor.SYSTEM_USER_ID, null);
    }

    private void assertBalance(String total) {
        BigDecimal actual = jdbc.queryForObject("SELECT total_balance FROM student_accounts WHERE id = ?",
                BigDecimal.class, accountId.toString());
        assertEquals(0, new BigDecimal(total).compareTo(actual), "total balance");
    }

    private Map<String, Object> prizeEntry() {
        return jdbc.queryForMap("SELECT id, amount, balance_after, source_reference_id FROM coins_ledgers "
                + "WHERE account_id = ? AND movement_type = ?", accountId.toString(), PRIZE);
    }

    private int prizes() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM coins_ledgers WHERE account_id = ? AND movement_type = ?",
                Integer.class, accountId.toString(), PRIZE);
    }

    private int processed(String eventId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM processed_events WHERE event_id = ?", Integer.class,
                eventId);
    }

    private int auditLines(String result) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM audit_entries WHERE action = 'CHEST_COIN_PRIZE_CREDITED' "
                + "AND result = ? AND account_id = ?", Integer.class, result, accountId.toString());
    }

    private int balanceCreditedCount() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM outbox_events WHERE event_type = 'BALANCE_CREDITED' "
                + "AND partition_key = ?", Integer.class, student + ":" + course);
    }

    private JsonNode balanceCredited() {
        assertEquals(1, balanceCreditedCount(), "one BALANCE_CREDITED");
        try {
            return mapper.readTree(jdbc.queryForObject("SELECT payload FROM outbox_events WHERE event_type = "
                    + "'BALANCE_CREDITED' AND partition_key = ?", String.class, student + ":" + course));
        } catch (java.io.IOException unreadable) {
            throw new AssertionError(unreadable);
        }
    }

    private double count(String result, String reason) {
        return meters.get(ChestCoinPrizeMetrics.CHEST_COIN_PRIZE).tag("result", result).tag("reason", reason)
                .counter().count();
    }
}
