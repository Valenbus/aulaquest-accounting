package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.repositories.accounts.JpaStudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.doAnswer;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * The isolation of CommandReplyProcessor against real MySQL 8 (HU133). Every command it runs
 * locks the account with lockByKey or lockById, and both make a plain read before the FOR UPDATE.
 * In REPEATABLE READ that plain read fixes the snapshot while the command waits for the lock, so a
 * plain read after the lock (the hold of the order, in a create) misses what another transaction
 * committed in between. The processor runs in READ COMMITTED so that a command sees it.
 *
 * <p>The race is forced, not waited for: a spy on the account repository stops the command right
 * after its plain read, until another transaction has created the hold of the same order and
 * committed. DELETE is fixture-only: the application never deletes holds nor accounts.</p>
 */
@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CommandReplyReadCommittedMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String PRODUCER = "topic-09-marketplace";
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final String RACE_THREAD = "command-reply-race";

    @Autowired
    private HoldEventListener listener;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private ObjectMapper mapper;
    @MockitoSpyBean
    private JpaStudentAccountRepository accountRepository;

    private final List<String> commandIds = new CopyOnWriteArrayList<>();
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
    }

    @AfterEach
    void deleteCreatedData() {
        for (String eventId : commandIds) {
            jdbc.update("DELETE FROM processed_events WHERE event_id = ?", eventId);
        }
        jdbc.update("DELETE FROM outbox_events WHERE partition_key LIKE ?", "%" + course);
        jdbc.update("DELETE FROM outbox_events WHERE aggregate_id IN "
                + "(SELECT id FROM coin_holds WHERE account_id = ?)", accountId.toString());
        jdbc.update("DELETE FROM coin_holds WHERE account_id = ?", accountId.toString());
        jdbc.update("DELETE FROM student_accounts WHERE id = ?", accountId.toString());
        commandIds.clear();
    }

    // Two creates of one order with different event_id (a retry of Market with a new event): the
    // second waits for the account lock while the first commits. It has to answer
    // HOLD_ALREADY_EXISTS at once. In REPEATABLE READ it did not see the hold, hit
    // UNIQUE(account_id, order_id) and failed as a technical error, retried by the transport.
    @Test
    void aCreateThatWaitedForTheLockSeesTheHoldCommittedMeanwhileAndIsRejected() throws Exception {
        String order = UUID.randomUUID().toString();
        CountDownLatch accountRead = new CountDownLatch(1);
        CountDownLatch otherCommitted = new CountDownLatch(1);
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            if (RACE_THREAD.equals(Thread.currentThread().getName())) {
                accountRead.countDown();
                assertTrue(otherCommitted.await(10, TimeUnit.SECONDS), "the first create did not commit");
            }
            return result;
        }).when(accountRepository).findByKey(new AccountKey(student, course));

        ExecutorService worker = Executors.newSingleThreadExecutor(task -> new Thread(TestOrganizations.inTestOrganization(task), RACE_THREAD));
        try {
            Future<?> second = worker.submit(() -> listener.onCommand(create(order, "250.00")));
            assertTrue(accountRead.await(10, TimeUnit.SECONDS), "the second create did not read the account");
            listener.onCommand(create(order, "100.00"));
            otherCommitted.countDown();
            second.get(20, TimeUnit.SECONDS);
        } finally {
            otherCommitted.countDown();
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
        }

        assertEquals(1, count("SELECT COUNT(*) FROM coin_holds WHERE account_id = ?", accountId.toString()));
        assertEquals("100.00", jdbc.queryForObject("SELECT amount FROM coin_holds WHERE account_id = ?",
                String.class, accountId.toString()));
        JsonNode rejection = mapper.readTree(jdbc.queryForObject("SELECT payload FROM outbox_events "
                + "WHERE aggregate_type = 'COIN_HOLD' AND event_type = 'HOLD_REJECTED' AND aggregate_id = ?",
                String.class, order));
        assertEquals("HOLD_ALREADY_EXISTS", rejection.get("reason").asText());
        assertEquals(commandIds.get(0), rejection.get("correlation_id").asText(),
                "the rejection answers the create that waited");
        assertEquals(0, new BigDecimal("100.00").compareTo(jdbc.queryForObject(
                "SELECT reserved_balance FROM student_accounts WHERE id = ?", BigDecimal.class,
                accountId.toString())), "only the first create reserved");
    }

    private EventEnvelope create(String order, String amount) {
        String eventId = UUID.randomUUID().toString();
        commandIds.add(eventId);
        String payload = "{\"student_id\":\"" + student + "\",\"course_id\":\"" + course + "\",\"order_id\":\""
                + order + "\",\"order_type\":\"DIRECT_PURCHASE\",\"amount\":" + amount + "}";
        return EventEnvelope.builder().eventId(eventId).eventType("HOLD_CREATE_REQUESTED").producer(PRODUCER)
                .payload(payload).build();
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }
}
