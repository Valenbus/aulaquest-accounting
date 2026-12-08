package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldExpirationScheduler;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.LedgerCleanup;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * Shared fixture of the coin-hold load tests (HU135): the concurrency test and the benchmark.
 *
 * <p>The commands go in through the same entry points the Kafka listeners call
 * ({@link HoldEventListener#onCommand} and {@link CollectiveChargeProcessor#process}), so
 * transactions, locks, idempotency, the outbox and the ledger are all real. Left out: the broker
 * and, for the collective charge, the envelope reading of {@code CollectiveChargeListener} and its
 * parser, since the command reaches the processor already parsed. Every account belongs to one course per test, which is how the cleanup finds the
 * outbox rows. DELETE is fixture-only: the application never deletes holds, entries nor
 * accounts.</p>
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.collective.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300",
        // The job only runs when a test calls it: scheduling is off in every test context
        // (accounting.messaging.scheduling-enabled=false), so it never fires in the middle.
        "app.holds.expiration.enabled=true"
})
abstract class AbstractCoinHoldLoadMySqlTest extends AbstractMySqlIntegrationTest {

    /** Producer of every command, as Market sends it. */
    protected static final String MARKET = "market-service";
    /** TTL of the auction and collective holds: long enough never to expire during a test. */
    protected static final long LONG_TTL_SECONDS = 3600;
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    protected HoldEventListener holdCommands;
    @Autowired
    protected CollectiveChargeProcessor collectiveCharges;
    @Autowired
    protected CoinHoldExpirationScheduler expirationJob;
    @Autowired
    protected AccountAccessService accounts;
    @Autowired
    protected CoinHoldRepository holds;
    @Autowired
    protected TransactionTemplate transaction;
    @Autowired
    protected JdbcTemplate jdbc;

    /** Thread-safe: the concurrent calls register their event ids too. */
    private final List<String> eventIds = new CopyOnWriteArrayList<>();
    private final Map<UUID, Boolean> createdAccounts = new ConcurrentHashMap<>();
    /** Course of every account of the current test. */
    protected String course;

    /**
     * An account of the test.
     * @param id account id
     * @param student student of the account
     */
    protected record Account(UUID id, String student) {
    }

    @BeforeEach
    void newCourse() {
        course = UUID.randomUUID().toString();
    }

    @AfterEach
    void deleteCreatedData() {
        eventIds.forEach(id -> jdbc.update("DELETE FROM processed_events WHERE event_id = ?", id));
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course + "%");
        for (UUID account : createdAccounts.keySet()) {
            jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                    + "(SELECT id FROM coin_holds WHERE account_id = ?)", account.toString());
            LedgerCleanup.delete(jdbc, "DELETE FROM coins_ledgers WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", account.toString());
            jdbc.update("DELETE FROM student_accounts WHERE id = ?", account.toString());
        }
        eventIds.clear();
        createdAccounts.clear();
    }

    /** Opens an account of this test's course with the given balance. */
    protected Account account(String balance) {
        String student = UUID.randomUUID().toString();
        UUID id = transaction.execute(status -> {
            StudentAccount account = accounts.create(new AccountKey(student, course),
                    UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalBalance(new BigDecimal(balance));
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.put(id, Boolean.TRUE);
        return new Account(id, student);
    }

    /**
     * Sends one hold command with a new event id.
     * @return the event id, which the reply carries as correlation_id
     */
    protected String send(String eventType, String payload) {
        String eventId = UUID.randomUUID().toString();
        sendAs(eventId, eventType, payload);
        return eventId;
    }

    /** Sends one hold command with the given event id: the same id twice is a redelivery. */
    protected void sendAs(String eventId, String eventType, String payload) {
        eventIds.add(eventId);
        holdCommands.onCommand(EventEnvelope.builder().eventId(eventId).eventType(eventType).producer(MARKET)
                .payload(payload).build());
    }

    /** HOLD_CREATE_REQUESTED; a direct purchase takes Accounting's TTL, the rest a long one. */
    protected String create(Account account, String order, HoldOrderType type, String amount) {
        String ttl = type == HoldOrderType.DIRECT_PURCHASE ? "" : ",\"ttl_seconds\":" + LONG_TTL_SECONDS;
        return send("HOLD_CREATE_REQUESTED", "{\"student_id\":\"" + account.student() + "\",\"course_id\":\""
                + course + "\",\"order_id\":\"" + order + "\",\"order_type\":\"" + type + "\",\"amount\":" + amount
                + ttl + "}");
    }

    protected String increase(UUID holdId, String newTotal) {
        return send("HOLD_INCREASE_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"new_total_amount\":"
                + newTotal + "}");
    }

    protected String confirm(UUID holdId) {
        return send("HOLD_CONFIRM_REQUESTED", confirmPayload(holdId));
    }

    protected static String confirmPayload(UUID holdId) {
        return "{\"hold_id\":\"" + holdId + "\"}";
    }

    protected String release(UUID holdId, String reason) {
        return send("HOLD_RELEASE_REQUESTED", "{\"hold_id\":\"" + holdId + "\",\"release_reason\":\"" + reason
                + "\"}");
    }

    /**
     * Sends one COLLECTIVE_PURCHASE_CONFIRM_REQUESTED.
     * @return the event id of the command
     */
    protected String charge(String goal, List<UUID> holdIds, BigDecimal total, CollectiveSettlement settlement) {
        String eventId = UUID.randomUUID().toString();
        eventIds.add(eventId);
        collectiveCharges.process(new CollectiveChargeContext(eventId, "COLLECTIVE_PURCHASE_CONFIRM_REQUESTED",
                MARKET), new CollectiveChargeCommand(goal, course, holdIds, total, settlement));
        return eventId;
    }

    /** Creates one PENDING hold through the command and returns its id. */
    protected UUID createdHold(Account account, HoldOrderType type, String amount) {
        String order = UUID.randomUUID().toString();
        create(account, order, type, amount);
        return holdOf(account, order);
    }

    /**
     * Writes a PENDING hold that is already due, as the expiration job finds it, and reserves its
     * amount in the same transaction. Commands cannot create one: the TTL is always in the future.
     */
    protected UUID dueHold(Account account, String amount, Instant expiresAt) {
        return transaction.execute(status -> {
            StudentAccount locked = accounts.lockById(account.id());
            CoinHoldEntity hold = CoinHoldEntity.create(new HoldOwner(account.id(), account.student(), course),
                    new HoldOrder(UUID.randomUUID().toString(), HoldOrderType.AUCTION_BID, new BigDecimal(amount)),
                    expiresAt, SystemActor.systemUserId());
            holds.insert(hold);
            entityOf(locked).setReservedBalance(locked.getReservedBalance().add(hold.getAmount()));
            accounts.saveLocked(locked);
            return hold.getId();
        });
    }

    protected UUID holdOf(Account account, String order) {
        return UUID.fromString(jdbc.queryForObject("SELECT id FROM coin_holds WHERE account_id = ? AND order_id = ?",
                String.class, account.id().toString(), order));
    }

    /** The reply the command got, read from the outbox by its correlation_id; null when there is none. */
    protected String replyTo(String eventId) {
        List<String> types = jdbc.queryForList("SELECT event_type FROM outbox_events WHERE "
                + "JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) = ?", String.class, eventId);
        return types.isEmpty() ? null : types.get(0);
    }

    /** The reason of the rejection the command got, or null when it was not rejected. */
    protected String rejectionReason(String eventId) {
        List<String> reasons = jdbc.queryForList("SELECT JSON_UNQUOTE(JSON_EXTRACT(payload, '$.reason')) "
                + "FROM outbox_events WHERE event_type IN ('HOLD_REJECTED', 'COLLECTIVE_PURCHASE_REJECTED') "
                + "AND JSON_UNQUOTE(JSON_EXTRACT(payload, '$.correlation_id')) = ?", String.class, eventId);
        return reasons.isEmpty() ? null : reasons.get(0);
    }

    protected BigDecimal balance(Account account, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM student_accounts WHERE id = ?", BigDecimal.class,
                account.id().toString());
    }

    protected BigDecimal pendingSum(Account account) {
        return jdbc.queryForObject("SELECT COALESCE(SUM(amount), 0) FROM coin_holds WHERE account_id = ? "
                + "AND status = 'PENDING'", BigDecimal.class, account.id().toString());
    }

    protected int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    protected String holdStatus(UUID holdId) {
        return jdbc.queryForObject("SELECT status FROM coin_holds WHERE id = ?", String.class, holdId.toString());
    }

    /** The invariant of every write: reservedBalance is the sum of the PENDING holds, never more. */
    protected void assertReservedMatchesPending(Account account) {
        assertEquals(0, pendingSum(account).compareTo(balance(account, "reserved_balance")),
                "reserved_balance has to be the sum of the PENDING holds");
    }

    protected static BigDecimal amount(String value) {
        return new BigDecimal(value);
    }
}
