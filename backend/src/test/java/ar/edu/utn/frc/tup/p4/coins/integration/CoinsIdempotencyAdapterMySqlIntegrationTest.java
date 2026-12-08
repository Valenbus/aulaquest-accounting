package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.services.coins.CoinReversalRequestHandler;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G3: the reversal handler with the real idempotency adapter over Persona 8's
 * processed_events, against MySQL. Only the real engine proves the native
 * registerIfAbsent answers 0 for a duplicate and joins the business rollback.
 */
@TestPropertySource(properties = {
        "app.coins.writer.enabled=true",
        "app.coins.reversal-handler.enabled=true"
})
class CoinsIdempotencyAdapterMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final String PRODUCER = "tema-12-backoffice";
    private static final String EVENT_TYPE = "COIN_LEDGER_REVERSAL_REQUESTED";

    @Autowired
    private ProcessedEventRepository idempotencyPort;

    @Autowired
    private CoinReversalRequestHandler handler;

    @Autowired
    private CoinsCreditService creditService;

    private UUID creditedAccount(BigDecimal amount) {
        UUID accountId = createAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), accountId, UUID.randomUUID().toString(), amount));
        return accountId;
    }

    private UUID originalEntry(UUID accountId) {
        return UUID.fromString(jdbcTemplate.queryForObject(
                "SELECT id FROM coins_ledgers WHERE account_id = ? AND reversion_of_id IS NULL",
                String.class, accountId.toString()));
    }

    private String savedResult(String eventId) {
        return transactionTemplate.execute(status -> idempotencyPort.findResultPayload(eventId).orElseThrow());
    }

    @Test
    @DisplayName("the native registration answers 1 the first time and 0 for a duplicate")
    void registerIfAbsentDetectsDuplicate() {
        String eventId = trackEvent(UUID.randomUUID().toString());

        List<Integer> answers = transactionTemplate.execute(status -> List.of(
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER),
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER)));

        assertEquals(List.of(1, 0), answers);
    }

    @Test
    @DisplayName("the same eventId in two organizations is two processings, and a duplicate only within one")
    void idempotencyIsPerOrganization() {
        String eventId = trackEvent(UUID.randomUUID().toString());

        List<Integer> answers = new java.util.ArrayList<>();
        for (String organization : List.of(TestOrganizations.TEST_ORGANIZATION_ID, TestOrganizations.OTHER, TestOrganizations.OTHER)) {
            try (OrganizationContext.Scope ignored = OrganizationContext.open(organization)) {
                answers.add(transactionTemplate.execute(status ->
                        idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER)));
            }
        }

        assertEquals(List.of(1, 1, 0), answers);
        assertEquals(List.of(TestOrganizations.TEST_ORGANIZATION_ID, TestOrganizations.OTHER), jdbcTemplate.queryForList(
                "SELECT organization_id FROM processed_events WHERE event_id = ? ORDER BY organization_id",
                String.class, eventId));
    }

    @Test
    @DisplayName("a rolled back registration leaves the event free to be processed again")
    void rollbackUndoesRegistration() {
        String eventId = trackEvent(UUID.randomUUID().toString());

        transactionTemplate.executeWithoutResult(status -> {
            idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER);
            status.setRollbackOnly();
        });

        assertEquals(1, (int) transactionTemplate.execute(status ->
                idempotencyPort.registerIfAbsent(eventId, EVENT_TYPE, PRODUCER)));
    }

    private List<String> replyEventIds(UUID accountId, String eventType) {
        return jdbcTemplate.queryForList(
                "SELECT event_id FROM outbox_events WHERE aggregate_id = ? AND event_type = ?",
                String.class, accountId.toString(), eventType);
    }

    @Test
    @DisplayName("an ADMIN reversal is applied once, its reply goes to the outbox and a redelivery resends it")
    void reversalIsAppliedOnceAndRedeliveryResendsTheSameReply() {
        UUID accountId = creditedAccount(new BigDecimal("50.00"));
        UUID original = originalEntry(accountId);
        String eventId = trackEvent(UUID.randomUUID().toString());
        CoinLedgerReversalRequest request = new CoinLedgerReversalRequest(eventId, PRODUCER, original,
                new BigDecimal("50.00"), "Credit applied twice by mistake", UUID.randomUUID(), "ADMIN");

        handler.handle(request);
        String firstResult = savedResult(eventId);
        List<String> firstReply = replyEventIds(accountId, "COIN_LEDGER_REVERSAL_COMPLETED");
        handler.handle(request);

        assertEquals(0, BigDecimal.ZERO.compareTo(persistedBalance(accountId)));
        assertEquals(2, ledgerRows(accountId));
        // The reversal applied once: one MOVEMENT_REVERSED, however many times it was delivered.
        assertEquals(1, replyEventIds(accountId, "MOVEMENT_REVERSED").size());
        // The reply sits in the outbox with the account as aggregate, and the redelivery
        // resends that very row (same eventId): the receiver deduplicates by it.
        assertEquals(1, firstReply.size());
        assertEquals(firstReply, replyEventIds(accountId, "COIN_LEDGER_REVERSAL_COMPLETED"));
        assertTrue(firstResult.contains(eventId));
        assertTrue(firstResult.contains(original.toString()));
        assertTrue(firstResult.contains(firstReply.get(0)));
        assertEquals(firstResult, savedResult(eventId));
    }

    @Test
    @DisplayName("a non-ADMIN request is answered with a NOT_AUTHORIZED rejection without touching the ledger")
    void rejectionIsSavedAndAnsweredWithoutLedgerChanges() {
        UUID accountId = creditedAccount(new BigDecimal("50.00"));
        String eventId = trackEvent(UUID.randomUUID().toString());
        CoinLedgerReversalRequest request = new CoinLedgerReversalRequest(eventId, PRODUCER,
                originalEntry(accountId), null, "Not allowed", UUID.randomUUID(), "STUDENT");

        handler.handle(request);
        List<String> firstReply = replyEventIds(accountId, "COIN_LEDGER_REVERSAL_REJECTED");
        handler.handle(request);

        assertEquals(0, new BigDecimal("50.00").compareTo(persistedBalance(accountId)));
        assertEquals(1, ledgerRows(accountId));
        assertTrue(savedResult(eventId).contains("NOT_AUTHORIZED"));
        assertEquals(1, firstReply.size());
        assertEquals(firstReply, replyEventIds(accountId, "COIN_LEDGER_REVERSAL_REJECTED"));
    }
}
