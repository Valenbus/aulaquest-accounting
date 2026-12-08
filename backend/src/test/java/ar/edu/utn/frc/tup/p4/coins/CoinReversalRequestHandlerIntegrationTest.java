package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinReversalReply;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalObservability;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalReplyChannel;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalRequestHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReversalMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coins.LedgerReversalServiceImpl;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import testconfig.CoinsWriteIntegrationConfiguration;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;

/** Real H2 idempotency and atomicity of the decoupled reversal handler. */
@SpringJUnitConfig(CoinsWriteIntegrationConfiguration.class)
class CoinReversalRequestHandlerIntegrationTest {

    private final CoinsCreditService creditService;
    private final CoinReversalRequestHandler handler;
    private final CoinsWriteIntegrationConfiguration.TestCoinsAccountPort accounts;
    private final CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outbox;
    private final CoinsWriteIntegrationConfiguration.TestCoinsIdempotencyPort idempotency;
    private final CoinsLedgerRepository ledgerRepository;
    private final LedgerWriteService writeService;
    private final PlatformTransactionManager transactionManager;
    private final TransactionTemplate transaction;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    @Autowired
    CoinReversalRequestHandlerIntegrationTest(CoinsCreditService credit, CoinReversalRequestHandler reversalHandler,
                                              CoinsWriteIntegrationConfiguration.TestCoinsAccountPort portDoubles,
                                              CoinsWriteIntegrationConfiguration.TestCoinsOutboxPort outboxDoubles,
                                              CoinsWriteIntegrationConfiguration.TestCoinsIdempotencyPort idempotencyDouble,
                                              CoinsLedgerRepository repository, LedgerWriteService writer,
                                              PlatformTransactionManager manager, DataSource dataSource) {
        this.creditService = credit;
        this.handler = reversalHandler;
        this.accounts = portDoubles;
        this.outbox = outboxDoubles;
        this.idempotency = idempotencyDouble;
        this.ledgerRepository = repository;
        this.writeService = writer;
        this.transactionManager = manager;
        this.transaction = new TransactionTemplate(manager);
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @BeforeEach
    void resetDoubles() {
        accounts.clear();
        outbox.reset();
        idempotency.clear();
    }

    @Test
    void appliesTheReversalRegistersIdempotencyAndSavesTheCompletedResponse() throws Exception {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());

        handler.handle(new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice", original, null,
                "Compra duplicada por error de doble click", adminId(), "ADMIN"));

        assertEquals(0, new BigDecimal("100.00").compareTo(accounts.balanceOf(account)));
        assertEquals(Long.valueOf(2), ledgerCount(account));
        // The credit's event, the reversal's event and the reply to the request.
        assertEquals(3, outbox.messages().size());
        assertEquals("MOVEMENT_REVERSED", outbox.messages().get(1).getEventType());
        OutboxMessage reply = outbox.messages().get(2);
        assertEquals("COIN_LEDGER_REVERSAL_COMPLETED", reply.getEventType());
        assertEquals("student-1:cohort-1", reply.getPartitionKey());

        assertTrue(idempotency.findResultPayload("evt-reversal").isPresent());
        JsonNode payload = savedReplyPayload("evt-reversal");
        assertEquals("evt-reversal", payload.get("correlation_id").asText());
        assertEquals(original.toString(), payload.get("ledger_entry_id").asText());
        assertEquals("cohort-1", payload.get("course_id").asText());
        // What is saved is the very reply that went to the outbox, with its eventId.
        assertEquals(reply.getEventId(), savedReply("evt-reversal").eventId());
    }

    @Test
    void aReversalThatWouldUncoverPendingHoldsIsRejectedAndCommitsOnlyTheRejection() throws Exception {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", "cohort-1", true, new BigDecimal("100.00"), new BigDecimal("110.00"));
        jdbc.update("insert into student_accounts (id) values (?)", account);
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());

        handler.handle(new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice", original, null,
                "Credito mal asignado", adminId(), "ADMIN"));

        assertEquals(0, new BigDecimal("125.50").compareTo(accounts.balanceOf(account)));
        assertEquals(Long.valueOf(1), ledgerCount(account));
        // The credit's event and the rejection reply: the failed attempt left nothing else.
        assertEquals(2, outbox.messages().size());
        assertEquals("COIN_LEDGER_REVERSAL_REJECTED", outbox.messages().get(1).getEventType());
        assertEquals("student-1:cohort-1", outbox.messages().get(1).getPartitionKey());
        assertEquals("REVERSAL_BLOCKED_BY_PENDING_HOLDS", savedReplyPayload("evt-reversal").get("reason").asText());
    }

    @Test
    void aRedeliveredEventIdNeverAppliesTheReversalTwiceAndKeepsTheSameSavedResponse() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());
        CoinLedgerReversalRequest request = new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice",
                original, null, "Compra duplicada", adminId(), "ADMIN");

        handler.handle(request);
        String firstPayload = idempotency.findResultPayload("evt-reversal").orElseThrow();
        handler.handle(request);
        String secondPayload = idempotency.findResultPayload("evt-reversal").orElseThrow();

        assertEquals(Long.valueOf(2), ledgerCount(account));
        assertEquals(3, outbox.messages().size());
        assertEquals(firstPayload, secondPayload);
        // The second delivery requeued the same reply, with the same eventId, and wrote nothing new.
        assertEquals(1, outbox.resent().size());
        assertEquals(outbox.messages().get(2).getEventId(), outbox.resent().get(0).getEventId());
        assertEquals(outbox.messages().get(2), outbox.resent().get(0));
    }

    @Test
    void twoDistinctEventIdsAgainstTheSameOriginalOnlyLetOneThroughViaTheHandler() throws Exception {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());

        handler.handle(new CoinLedgerReversalRequest("evt-reversal-1", "tema-12-backoffice", original, null,
                "first request", adminId(), "ADMIN"));
        handler.handle(new CoinLedgerReversalRequest("evt-reversal-2", "tema-12-backoffice", original, null,
                "second request", adminId(), "ADMIN"));

        assertEquals(Long.valueOf(2), ledgerCount(account));
        assertTrue(idempotency.findResultPayload("evt-reversal-1").isPresent());
        assertEquals("ALREADY_REVERSED", savedReplyPayload("evt-reversal-2").get("reason").asText());
    }

    @Test
    void losingTheUniqueConstraintRaceRollsEverythingBackAndTheRedeliveryIsRejectedCleanly() throws Exception {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());
        handler.handle(new CoinLedgerReversalRequest("evt-reversal-1", "tema-12-backoffice", original, null,
                "first request", adminId(), "ADMIN"));
        CoinReversalRequestHandler raceLoser = handlerBlindToCommittedReversals();
        CoinLedgerReversalRequest late = new CoinLedgerReversalRequest("evt-reversal-2", "tema-12-backoffice",
                original, null, "second request", adminId(), "ADMIN");

        // Called as in production: the handler opens its own transactions and none is open outside.
        assertThrows(DataIntegrityViolationException.class, () -> raceLoser.handle(late));

        assertEquals(Long.valueOf(2), ledgerCount(account));
        assertEquals(0, new BigDecimal("100.00").compareTo(accounts.balanceOf(account)));
        assertTrue(idempotency.findResultPayload("evt-reversal-2").isEmpty());

        handler.handle(late);

        assertEquals(Long.valueOf(2), ledgerCount(account));
        assertEquals("ALREADY_REVERSED", savedReplyPayload("evt-reversal-2").get("reason").asText());
    }

    @Test
    void callingTheHandlerInsideATransactionFailsFastAndWritesNothing() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());
        int outboxBefore = outbox.messages().size();
        CoinLedgerReversalRequest request = new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice",
                original, null, "reason", adminId(), "ADMIN");

        // The contract is "call it without a transaction": the code enforces it instead of
        // letting a rejection join the failed attempt's transaction and never be answered.
        assertThrows(IllegalTransactionStateException.class,
                () -> transaction.executeWithoutResult(status -> handler.handle(request)));

        assertEquals(Long.valueOf(1), ledgerCount(account));
        assertTrue(idempotency.findResultPayload("evt-reversal").isEmpty());
        assertEquals(outboxBefore, outbox.messages().size());
    }

    @Test
    void aRejectedRequestSavesTheRejectionAndNeverTouchesTheLedger() {
        UUID missingOriginal = UUID.randomUUID();

        handler.handle(new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice", missingOriginal, null,
                "reason", adminId(), "ADMIN"));

        assertTrue(idempotency.findResultPayload("evt-reversal").isPresent());
        // Nothing was written to the ledger, but the request is answered.
        assertEquals(1, outbox.messages().size());
        OutboxMessage reply = outbox.messages().get(0);
        assertEquals("COIN_LEDGER_REVERSAL_REJECTED", reply.getEventType());
        assertEquals(missingOriginal.toString(), reply.getPartitionKey());
    }

    @Test
    void anUnrecognizedActorRoleIsRejectedWithoutRegisteringAsCompleted() {
        UUID account = seededActiveAccount(new BigDecimal("100.00"));
        UUID original = transaction.execute(status ->
                creditService.applyChallengeCredit("evt-credit", account, "challenge-1",
                        new BigDecimal("25.50")).getId());

        handler.handle(new CoinLedgerReversalRequest("evt-reversal", "tema-12-backoffice", original, null,
                "reason", adminId(), "STUDENT"));

        assertEquals(Long.valueOf(1), ledgerCount(account));
        assertFalse(outbox.messages().stream().anyMatch(m -> "MOVEMENT_REVERSED".equals(m.getEventType())));
    }

    /**
     * Handler whose duplicate pre-check misses an already committed reversal, like a MySQL
     * REPEATABLE READ snapshot taken before the account lock was granted, so the insert has
     * to hit the real unique constraint on reversion_of_id.
     */
    private CoinReversalRequestHandler handlerBlindToCommittedReversals() {
        CoinsLedgerRepository blind = spy(ledgerRepository);
        doReturn(Optional.empty()).when(blind).findByReversionOfIdForUpdate(any());
        return new CoinReversalRequestHandlerImpl(new CoinReversalReplyChannel(idempotency, outbox),
                new LedgerReversalServiceImpl(blind, accounts, writeService, new AuditLogger()), accounts,
                ledgerRepository, transactionManager, mapper, new CoinReversalObservability(new AuditLogger(),
                        new CoinsReversalMetrics(new SimpleMeterRegistry())));
    }

    /** The reply as saved with the request: the very message that went to the outbox. */
    private StoredCoinReversalReply savedReply(String eventId) throws Exception {
        return mapper.readValue(idempotency.findResultPayload(eventId).orElseThrow(), StoredCoinReversalReply.class);
    }

    /** Business payload of the saved reply. */
    private JsonNode savedReplyPayload(String eventId) throws Exception {
        return mapper.readTree(savedReply(eventId).payload());
    }

    private UUID adminId() {
        return UUID.fromString("00000000-0000-0000-0000-0000000000ff");
    }

    private UUID seededActiveAccount(BigDecimal balance) {
        UUID account = UUID.randomUUID();
        accounts.seed(account, "student-1", "cohort-1", true, balance);
        jdbc.update("insert into student_accounts (id) values (?)", account);
        return account;
    }

    private Long ledgerCount(UUID account) {
        return jdbc.queryForObject("select count(*) from coins_ledgers where account_id = ?", Long.class,
                account);
    }
}
