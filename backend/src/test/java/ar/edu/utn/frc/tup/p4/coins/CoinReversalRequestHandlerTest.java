package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalCompletedNotice;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.StoredCoinReversalReply;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.LedgerEntryNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.exceptions.messaging.MalformedInboundEventException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalObservability;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalReplyChannel;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinReversalRequestHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsReversalMetrics;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Coordination of the reversal handler: what it answers, in which transaction and what it resends.
 * Real persistence and atomicity live in the integration suite.
 */
class CoinReversalRequestHandlerTest {

    private static final String REQUESTED = "COIN_LEDGER_REVERSAL_REQUESTED";
    private static final String PRODUCER = "tema-12-backoffice";
    private static final UUID ORIGINAL = UUID.randomUUID();
    private static final UUID ADMIN = UUID.fromString("00000000-0000-0000-0000-0000000000ff");
    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private final ProcessedEventRepository idempotencyPort = mock(ProcessedEventRepository.class);
    private final LedgerReversalService reversalService = mock(LedgerReversalService.class);
    private final CoinsAccountPort accountPort = mock(CoinsAccountPort.class);
    private final OutboxEventPort outboxPort = mock(OutboxEventPort.class);
    private final CoinsLedgerRepository ledgerRepository = mock(CoinsLedgerRepository.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();

    private final CoinReversalRequestHandlerImpl handler = new CoinReversalRequestHandlerImpl(
            new CoinReversalReplyChannel(idempotencyPort, outboxPort), reversalService, accountPort,
            ledgerRepository, transactionManager, mapper,
            new CoinReversalObservability(new AuditLogger(), new CoinsReversalMetrics(registry)));

    @BeforeEach
    void openTransactions() {
        when(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus.class));
    }

    private CoinLedgerReversalRequest request(BigDecimal expectedAmount) {
        return new CoinLedgerReversalRequest("evt-1", PRODUCER, ORIGINAL, expectedAmount, "Compra duplicada", ADMIN,
                "ADMIN");
    }

    @Test
    void aNewRequestAppliesTheReversalAndPublishesTheCompletedReply() throws Exception {
        stubRegistered();
        CoinsLedgerEntryEntity reversal = CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT,
                new BigDecimal("-25.50"), new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, "challenge-1",
                ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", ADMIN.toString());
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenReturn(reversal);
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("100.00")));

        handler.handle(request(null));

        OutboxMessage message = appendedMessage();
        assertEquals("COIN_LEDGER_REVERSAL_COMPLETED", message.getEventType());
        assertEquals("COINS_LEDGER", message.getAggregateType());
        // Like every COINS_LEDGER row, the aggregate is the account, not the entry.
        assertEquals(ACCOUNT.toString(), message.getAggregateId());
        assertEquals("student-1:cohort-1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("evt-1", payload.get("correlation_id").asText());
        assertEquals(reversal.getId().toString(), payload.get("reversal_entry_id").asText());
        assertEquals(ORIGINAL.toString(), payload.get("ledger_entry_id").asText());
        assertEquals("student-1", payload.get("student_id").asText());
        assertEquals("cohort-1", payload.get("course_id").asText());
        assertEquals(0, new BigDecimal("100.00").compareTo(payload.get("total_balance").decimalValue()));
        assertEquals(message.getEventId(), savedReply().eventId());
    }

    @Test
    void aRepeatedRequestResendsTheSavedReplyWithTheSameEventIdAndNeverReprocesses() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        OutboxMessage original = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "student-1:cohort-1",
                "COIN_LEDGER_REVERSAL_COMPLETED", "{\"correlation_id\":\"evt-1\"}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(original))));

        handler.handle(request(null));

        verify(outboxPort).resend(original);
        verify(outboxPort, never()).append(any());
        verify(reversalService, never()).reverseTransaction(any(), any(), any(), any(), any());
        verify(idempotencyPort, never()).saveResultPayload(any(), any());
    }

    @Test
    void aRepeatedRequestWhoseSavedReplyPredatesThePublishedOneIsNotResentNorFails() {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        when(idempotencyPort.findResultPayload("evt-1")).thenReturn(Optional.of(
                "{\"correlation_id\":\"evt-1\",\"ledger_entry_id\":\"" + ORIGINAL + "\"}"));

        handler.handle(request(null));

        verify(outboxPort, never()).resend(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void anOldShapeReplySerializedForRealIsNotResentEvenWithAStrictMapper() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        // The reply as it was saved before the change: the notice itself, with a field the reply does not have.
        String oldShape = mapper.writeValueAsString(new CoinLedgerReversalCompletedNotice("evt-1", ORIGINAL,
                UUID.randomUUID(), "student-1", "cohort-1", new BigDecimal("-25.50"), new BigDecimal("100.00")));
        when(idempotencyPort.findResultPayload("evt-1")).thenReturn(Optional.of(oldShape));

        // new MappersConfig().objectMapper() fails on unknown properties: the check must not depend on it ignoring them.
        handler.handle(request(null));

        verify(outboxPort, never()).resend(any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void aSavedReplyMissingSomeOfItsFieldsIsATechnicalFailureWithAClearMessage() {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        when(idempotencyPort.findResultPayload("evt-1")).thenReturn(Optional.of(
                "{\"event_id\":\"reply-1\",\"aggregate_type\":\"COINS_LEDGER\",\"aggregate_id\":\"agg-1\","
                        + "\"partition_key\":\"k\",\"payload\":\"{}\"}"));

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> handler.handle(request(null)));

        assertTrue(failure.getMessage().contains("incomplete"));
        verify(outboxPort, never()).resend(any());
    }

    @Test
    void aRepeatedRequestRegisteredWithoutAReplyIsATechnicalFailure() {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        when(idempotencyPort.findResultPayload("evt-1")).thenReturn(Optional.empty());

        assertThrows(IllegalStateException.class, () -> handler.handle(request(null)));
    }

    @Test
    void aKnownBusinessRejectionIsPublishedKeyedByTheStudentOfTheOriginalEntry() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new DuplicateReversalException(ORIGINAL));
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("125.50")));

        handler.handle(request(null));

        OutboxMessage message = appendedMessage();
        assertEquals("COIN_LEDGER_REVERSAL_REJECTED", message.getEventType());
        assertEquals(ACCOUNT.toString(), message.getAggregateId());
        assertEquals("student-1:cohort-1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("evt-1", payload.get("correlation_id").asText());
        assertEquals("ALREADY_REVERSED", payload.get("reason").asText());
        assertEquals(ORIGINAL.toString(), payload.get("ledger_entry_id").asText());
        assertEquals(message.getEventId(), savedReply().eventId());
    }

    @Test
    void aRejectionOfAnEntryThatDoesNotExistIsKeyedByTheEntryItself() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));

        handler.handle(request(null));

        OutboxMessage message = appendedMessage();
        // No entry means no account: both the aggregate and the key fall back to the entry id.
        assertEquals(ORIGINAL.toString(), message.getAggregateId());
        assertEquals(ORIGINAL.toString(), message.getPartitionKey());
        assertEquals("LEDGER_ENTRY_NOT_FOUND", mapper.readTree(message.getPayload()).get("reason").asText());
    }

    @Test
    void theRejectionMessageIsTheFixedTextOfItsReasonNotTheTextOfTheException() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new DuplicateReversalException(ORIGINAL));

        handler.handle(request(null));

        JsonNode payload = mapper.readTree(appendedMessage().getPayload());
        assertEquals(CoinLedgerReversalRejectionReason.ALREADY_REVERSED.getMessage(),
                payload.get("message").asText());
        assertFalse(payload.get("message").asText().contains(ORIGINAL.toString()));
    }

    @Test
    void aBlockedReversalDoesNotPublishTheBalancesNorTheAccountId() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new ReversalBlockedByPendingHoldsException(ACCOUNT, new BigDecimal("50.00"),
                        new BigDecimal("80.00")));

        handler.handle(request(null));

        String published = appendedMessage().getPayload();
        assertEquals(CoinLedgerReversalRejectionReason.REVERSAL_BLOCKED_BY_PENDING_HOLDS.getMessage(),
                mapper.readTree(published).get("message").asText());
        for (String secret : new String[] {"50.00", "80.00", ACCOUNT.toString()}) {
            assertFalse(published.contains(secret), "the reply leaks " + secret + ": " + published);
        }
    }

    @Test
    void aMismatchedAmountDoesNotPublishTheRealAmountOfTheEntry() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada",
                new BigDecimal("999.00"))).thenThrow(
                new ExpectedAmountMismatchException(new BigDecimal("999.00"), new BigDecimal("25.50")));

        handler.handle(request(new BigDecimal("999.00")));

        assertFalse(appendedMessage().getPayload().contains("25.50"));
    }

    @Test
    void anUnrecognizedRoleIsNotEchoedInTheRejection() {
        stubRegistered();

        handler.handle(new CoinLedgerReversalRequest("evt-1", PRODUCER, ORIGINAL, null, "Compra duplicada", ADMIN,
                "ROL-RARO-123"));

        assertFalse(appendedMessage().getPayload().contains("ROL-RARO-123"));
    }

    @Test
    void everyReasonHasItsOwnNonBlankFixedMessage() {
        List<String> messages = java.util.Arrays.stream(CoinLedgerReversalRejectionReason.values())
                .map(CoinLedgerReversalRejectionReason::getMessage).toList();

        assertTrue(messages.stream().noneMatch(text -> text == null || text.isBlank()));
        assertEquals(messages.size(), messages.stream().distinct().count());
    }

    @Test
    void aRejectionDoesNotReadTheEntryOrTheAccountAgainBecauseTheAttemptAlreadyResolvedThem() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new DuplicateReversalException(ORIGINAL));
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("125.50")));

        handler.handle(request(null));

        verify(ledgerRepository, times(1)).findById(ORIGINAL);
        verify(accountPort, times(1)).findById(ACCOUNT);
    }

    @Test
    void aRequestWithoutLedgerEntryIdIsMalformedAndTouchesNothing() {
        CoinLedgerReversalRequest withoutEntry = new CoinLedgerReversalRequest("evt-1", PRODUCER, null, null,
                "Compra duplicada", ADMIN, "STUDENT");

        assertThrows(MalformedInboundEventException.class, () -> handler.handle(withoutEntry));

        verify(transactionManager, never()).getTransaction(any());
        verify(idempotencyPort, never()).registerIfAbsent(any(), any(), any());
        verify(outboxPort, never()).append(any());
    }

    @Test
    void theRejectionLeavesItsAuditLineOnlyAfterTheCommit() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));

        List<String> lines = captureAudit(() -> handler.handle(request(null)));

        assertEquals(1, lines.size());
        String line = lines.get(0);
        Map<String, String> fields = AuditLogCapture.fields(line);
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("LEDGER_ENTRY_NOT_FOUND", fields.get("reason"));
        assertEquals("evt-1", fields.get("eventId"));
        assertEquals(ORIGINAL.toString(), fields.get("reference"));
        // The command acts on behalf of a person: that person is the actor, with the declared role.
        assertEquals("USER", fields.get("actorType"));
        assertEquals(ADMIN.toString(), fields.get("actor"));
        assertEquals("ADMIN", fields.get("role"));
        // The entry does not exist, so there is no account to name.
        assertEquals("-", fields.get("accountId"));
        assertFalse(line.contains("duplicada"), "the free-text description must not be logged");
    }

    @Test
    void aRejectionOfAnExistingEntryNamesItsAccount() {
        stubRegistered();
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("100.00")));
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new DuplicateReversalException(ORIGINAL));

        List<String> lines = captureAudit(() -> handler.handle(request(null)));

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals("ALREADY_REVERSED", fields.get("reason"));
    }

    @Test
    void aRequestWithoutActorIsAuditedWithTheServiceThatSentIt() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, null, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new UnauthorizedReversalActorException("A reversal requires an actor identifier"));
        CoinLedgerReversalRequest anonymous = new CoinLedgerReversalRequest("evt-1", PRODUCER, ORIGINAL, null,
                "Compra duplicada", null, "ADMIN");

        List<String> lines = captureAudit(() -> handler.handle(anonymous));

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("SERVICE", fields.get("actorType"));
        assertEquals(PRODUCER, fields.get("actor"));
        assertEquals("NOT_AUTHORIZED", fields.get("reason"));
    }

    @Test
    void aRepeatedRequestIsAuditedAsDuplicate() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        OutboxMessage original = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "k",
                "COIN_LEDGER_REVERSAL_COMPLETED", "{}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(original))));

        List<String> lines = captureAudit(() -> handler.handle(request(null)));

        assertEquals(1, lines.size());
        Map<String, String> fields = AuditLogCapture.fields(lines.get(0));
        assertEquals("DUPLICATE", fields.get("result"));
        assertEquals("evt-1", fields.get("eventId"));
        assertEquals(ORIGINAL.toString(), fields.get("reference"));
    }

    @Test
    void aRejectionWhoseCommitFailsLeavesNoAuditLine() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));
        doThrow(new IllegalStateException("connection lost")).when(transactionManager).commit(any());

        List<String> lines = captureAudit(() ->
                assertThrows(IllegalStateException.class, () -> handler.handle(request(null))));

        assertTrue(lines.isEmpty(), "a rejection that was never saved must not be audited");
    }

    @Test
    void aRejectionResolvedByAnotherDeliveryIsNotAuditedAgain() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(1, 0);
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));
        OutboxMessage resolved = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "k",
                "COIN_LEDGER_REVERSAL_REJECTED", "{}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(resolved))));

        List<String> lines = captureAudit(() -> handler.handle(request(null)));

        // The other delivery already audited the rejection: this one is only a duplicate.
        assertEquals(1, lines.size());
        assertEquals("DUPLICATE", AuditLogCapture.fields(lines.get(0)).get("result"));
    }

    @Test
    void theRejectionRunsInASecondTransactionThatRegistersTheRequestAgain() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));

        handler.handle(request(null));

        // The attempt registers and rolls back; the rejection registers again in its own transaction.
        verify(idempotencyPort, times(2)).registerIfAbsent("evt-1", REQUESTED, PRODUCER);
        verify(transactionManager, times(2)).getTransaction(any());
        verify(transactionManager, times(1)).rollback(any());
        verify(transactionManager, times(1)).commit(any());
        verify(idempotencyPort, times(1)).saveResultPayload(eq("evt-1"), any());
    }

    @Test
    void ifAnotherDeliveryResolvedTheRequestMeanwhileTheRejectionResendsTheSavedReplyInstead() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(1, 0);
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));
        OutboxMessage resolved = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "k",
                "COIN_LEDGER_REVERSAL_COMPLETED", "{}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(resolved))));

        handler.handle(request(null));

        verify(outboxPort).resend(resolved);
        verify(outboxPort, never()).append(any());
    }

    @Test
    void inactiveAccountMapsToAccountStateNotAllowed() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new AccountInactiveException(ACCOUNT));

        handler.handle(request(null));

        assertRejectionReason("ACCOUNT_STATE_NOT_ALLOWED");
    }

    @Test
    void pendingHoldsBlockMapsToReversalBlockedByPendingHolds() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new ReversalBlockedByPendingHoldsException(ACCOUNT, new BigDecimal("50.00"),
                        new BigDecimal("80.00")));

        handler.handle(request(null));

        assertRejectionReason("REVERSAL_BLOCKED_BY_PENDING_HOLDS");
    }

    @Test
    void unrecognizedActorRoleIsRejectedAsNotAuthorizedWithoutCallingTheReversalService() throws Exception {
        stubRegistered();

        handler.handle(new CoinLedgerReversalRequest("evt-1", PRODUCER, ORIGINAL, null, "Compra duplicada", ADMIN,
                "STUDENT"));

        verify(reversalService, never()).reverseTransaction(any(), any(), any(), any(), any());
        assertRejectionReason("NOT_AUTHORIZED");
    }

    @Test
    void aProfessorOnTheDirectRequestIsRefusedByTheDirectReversal() throws Exception {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.PROFESSOR, "Compra duplicada", null))
                .thenThrow(new UnauthorizedReversalActorException("not for a professor"));

        handler.handle(new CoinLedgerReversalRequest("evt-1", PRODUCER, ORIGINAL, null, "Compra duplicada", ADMIN,
                "PROFESSOR"));

        // The direct channel never uses the variant that accepts a professor.
        verify(reversalService, never()).reverseChallengeTransactions(any(), any(), any(), any());
        assertRejectionReason("NOT_AUTHORIZED");
    }

    @Test
    void anUnexpectedFailurePropagatesWithoutAnsweringAnything() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> handler.handle(request(null)));

        verify(outboxPort, never()).append(any());
        verify(idempotencyPort, never()).saveResultPayload(any(), any());
        // Only the attempt registered: a technical failure never opens the rejection transaction.
        verify(idempotencyPort, times(1)).registerIfAbsent("evt-1", REQUESTED, PRODUCER);
    }

    private double count(String result, String reason) {
        return registry.get(CoinsReversalMetrics.REVERSAL).tag("result", result)
                .tag("reason", reason).counter().count();
    }

    private double totalCounted() {
        return registry.find(CoinsReversalMetrics.REVERSAL).counters().stream().mapToDouble(Counter::count).sum();
    }

    @Test
    void aReversalThatCommitsIsCountedAsCompleted() {
        stubRegistered();
        CoinsLedgerEntryEntity reversal = CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT,
                new BigDecimal("-25.50"), new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, "challenge-1",
                ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", ADMIN.toString());
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenReturn(reversal);
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("100.00")));

        handler.handle(request(null));

        assertEquals(1, count("completed", "none"));
        assertEquals(1, totalCounted());
    }

    @Test
    void aReversalWhoseCommitFailsIsNotCounted() {
        stubRegistered();
        CoinsLedgerEntryEntity reversal = CoinsLedgerEntryEntity.record(UUID.randomUUID(), ACCOUNT,
                new BigDecimal("-25.50"), new BigDecimal("100.00"), CoinMovementType.COINS_REVERSAL, "challenge-1",
                ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", ADMIN.toString());
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenReturn(reversal);
        when(ledgerRepository.findById(ORIGINAL)).thenReturn(Optional.of(originalEntry()));
        when(accountPort.findById(ACCOUNT)).thenReturn(
                new CoinsAccountHandleStub(ACCOUNT, "student-1", "cohort-1", true, new BigDecimal("100.00")));
        doThrow(new IllegalStateException("connection lost")).when(transactionManager).commit(any());

        assertThrows(IllegalStateException.class, () -> handler.handle(request(null)));

        assertEquals(0, totalCounted());
    }

    @Test
    void aRejectionIsCountedWithItsReasonInLowerCase() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));

        handler.handle(request(null));

        assertEquals(1, count("rejected", "ledger_entry_not_found"));
        assertEquals(1, totalCounted());
    }

    @Test
    void aRejectionWhoseCommitFailsIsNotCounted() {
        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));
        doThrow(new IllegalStateException("connection lost")).when(transactionManager).commit(any());

        assertThrows(IllegalStateException.class, () -> handler.handle(request(null)));

        assertEquals(0, totalCounted());
    }

    @Test
    void aRepeatedRequestIsCountedAsResentAndNotAsCompleted() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        OutboxMessage original = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "student-1:cohort-1",
                "COIN_LEDGER_REVERSAL_COMPLETED", "{\"correlation_id\":\"evt-1\"}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(original))));

        handler.handle(request(null));

        assertEquals(1, count("resent", "none"));
        assertEquals(1, totalCounted());
    }

    @Test
    void aRepeatedRequestWithNothingToResendIsNotCounted() {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(0);
        when(idempotencyPort.findResultPayload("evt-1")).thenReturn(Optional.of(
                "{\"correlation_id\":\"evt-1\",\"ledger_entry_id\":\"" + ORIGINAL + "\"}"));

        handler.handle(request(null));

        assertEquals(0, totalCounted());
    }

    @Test
    void aRejectionResolvedByAnotherDeliveryIsCountedAsResentNotAsRejected() throws Exception {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(1, 0);
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new LedgerEntryNotFoundException(ORIGINAL));
        OutboxMessage resolved = new OutboxMessage("reply-1", "COINS_LEDGER", "agg-1", "k",
                "COIN_LEDGER_REVERSAL_REJECTED", "{}");
        when(idempotencyPort.findResultPayload("evt-1"))
                .thenReturn(Optional.of(mapper.writeValueAsString(StoredCoinReversalReply.of(resolved))));

        handler.handle(request(null));

        assertEquals(1, count("resent", "none"));
        assertEquals(1, totalCounted());
    }

    @Test
    void aMalformedRequestAndATechnicalFailureAreNotCounted() {
        CoinLedgerReversalRequest withoutEntry = new CoinLedgerReversalRequest("evt-1", PRODUCER, null, null,
                "Compra duplicada", ADMIN, "ADMIN");
        assertThrows(MalformedInboundEventException.class, () -> handler.handle(withoutEntry));

        stubRegistered();
        when(reversalService.reverseTransaction(ORIGINAL, ADMIN, ActorRole.ADMIN, "Compra duplicada", null))
                .thenThrow(new IllegalStateException("db down"));
        assertThrows(IllegalStateException.class, () -> handler.handle(request(null)));

        assertEquals(0, totalCounted());
    }

    private static CoinsLedgerEntryEntity originalEntry() {
        return CoinsLedgerEntryEntity.record(ORIGINAL, ACCOUNT, new BigDecimal("25.50"),
                new BigDecimal("125.50"), CoinMovementType.CHALLENGE_CREDIT, "challenge-1", null, null, null, null,
                "system");
    }

    private static List<String> captureAudit(Runnable action) {
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            action.run();
            return captured.lines("COINS_REVERSAL");
        }
    }

    private void stubRegistered() {
        when(idempotencyPort.registerIfAbsent("evt-1", REQUESTED, PRODUCER)).thenReturn(1);
        when(idempotencyPort.saveResultPayload(eq("evt-1"), any())).thenReturn(1);
    }

    private OutboxMessage appendedMessage() {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outboxPort).append(captor.capture());
        return captor.getValue();
    }

    private StoredCoinReversalReply savedReply() throws Exception {
        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(idempotencyPort).saveResultPayload(eq("evt-1"), captor.capture());
        return mapper.readValue(captor.getValue(), StoredCoinReversalReply.class);
    }

    private void assertRejectionReason(String expected) throws Exception {
        JsonNode payload = mapper.readTree(appendedMessage().getPayload());
        assertEquals(expected, payload.get("reason").asText());
    }
}
