package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldExpiredException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InsufficientBalanceException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidAmountException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.slf4j.event.Level;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Hold commands over the real CommandReplyProcessor: transaction boundaries, idempotency,
 * rejection mapping and audit lines. Only the transaction manager, the idempotency
 * registry and the outbox are doubles.
 */
class HoldCommandProcessorTest {
    private static final String PRODUCER = "topic-09-marketplace";
    private static final Instant NOW = Instant.parse("2026-09-26T12:00:00Z");

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final HoldTransactionService holdService = mock(HoldTransactionService.class);
    private final CoinHoldRepository holdRepository = mock(CoinHoldRepository.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper().registerModule(new JavaTimeModule())
            .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private HoldCommandProcessor processor;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
        processor = new HoldCommandProcessor(new CommandReplyProcessor(transactionManager, processedEvents, outbox,
                mapper), holdService, holdRepository, mapper, Clock.fixed(NOW, ZoneOffset.UTC), new AuditLogger(),
                new CoinHoldMetrics(registry));
    }

    @Test
    void appliedCommandLeavesAnAuditLineWithItsKeyData() {
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            String eventId = UUID.randomUUID().toString();
            CoinHoldEntity hold = hold(UUID.randomUUID().toString());
            when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
            when(holdService.confirmHold(hold.getId(), null)).thenReturn(hold);

            processor.process(context(eventId, CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                    new HoldCommand.Confirm(hold.getId()));

            assertEquals(1, captured.lines("HOLD_CONFIRM").size());
            Map<String, String> fields = AuditLogCapture.fields(captured.lines("HOLD_CONFIRM").get(0));
            assertEquals("SERVICE", fields.get("actorType"));
            assertEquals(PRODUCER, fields.get("actor"));
            assertEquals(hold.getAccountId().toString(), fields.get("accountId"));
            assertEquals(hold.getId().toString(), fields.get("reference"));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(eventId, fields.get("eventId"));
            assertEquals("HOLD_CONFIRMED", fields.get("reply"));
            assertEquals(hold.getOrderId(), fields.get("orderId"));
            assertEquals("50.00", fields.get("amount"));
        }
        assertEquals(1, commands("confirm", "applied", "none"), "counted with the same outcome as the audit");
    }

    @Test
    void rejectedCommandLeavesAnAuditLineWithItsReason() {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED), create(order));

            assertEquals(1, captured.lines("HOLD_CREATE").size());
            Map<String, String> fields = AuditLogCapture.fields(captured.lines("HOLD_CREATE").get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("INSUFFICIENT_BALANCE", fields.get("reason"));
            assertEquals(eventId, fields.get("eventId"));
            // A create has no hold yet: the order is what identifies it.
            assertEquals("-", fields.get("reference"));
            assertEquals(order, fields.get("aggregateId"));
            assertEquals(1, commands("create", "rejected", "insufficient_balance"));
            assertEquals(0, commands("create", "applied", "none"), "the rolled back attempt is not counted");
        }
    }

    @Test
    void redeliveredCommandLeavesAnAuditLineAsDuplicate() throws Exception {
        String eventId = UUID.randomUUID().toString();
        StoredCommandReply stored = new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CREATED", "COIN_HOLD",
                UUID.randomUUID().toString(), "s1:c1", "{\"hold_id\":\"x\"}");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(eventId)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED),
                    create(UUID.randomUUID().toString()));

            assertEquals(1, captured.lines("HOLD_CREATE").size());
            Map<String, String> fields = AuditLogCapture.fields(captured.lines("HOLD_CREATE").get(0));
            assertEquals("DUPLICATE", fields.get("result"));
            assertEquals(eventId, fields.get("eventId"));
        }
        assertEquals(1, commands("create", "duplicate", "none"));
        assertEquals(0, commands("create", "applied", "none"), "a redelivery applies nothing again");
    }

    private double commands(String command, String result, String reason) {
        return registry.get(CoinHoldMetrics.COMMANDS)
                .tag("command", command).tag("transport", "kafka").tag("result", result).tag("reason", reason)
                .counter().count();
    }

    @Test
    void negativeBalanceOnConfirmIsLoggedAsCriticalAndStillRejected() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        String eventId = UUID.randomUUID().toString();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(hold.getId(), null))
                .thenThrow(new NegativeBalanceDebitException("reservedBalance exceeds totalBalance"));
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));

        List<LogCapture.Line> errors = captureErrors(() -> processor.process(
                context(eventId, CoinHoldCommandType.HOLD_CONFIRM_REQUESTED), new HoldCommand.Confirm(hold.getId())));
        // The internal detail stays in the log: Market gets the message of an insufficient balance (#516).
        assertEquals("Insufficient available balance",
                mapper.readTree(appended().getPayload()).get("message").asText());

        assertEquals(1, errors.size());
        Map<String, String> fields = AuditLogCapture.fields(errors.get(0).message());
        assertEquals("CRITICAL", fields.get("result"));
        assertEquals("TOTAL_BALANCE_BELOW_RESERVED", fields.get("reason"));
        assertEquals(hold.getId().toString(), fields.get("reference"));
        assertEquals(eventId, fields.get("eventId"));
        assertEquals("INSUFFICIENT_BALANCE", mapper.readTree(appended().getPayload()).get("reason").asText());
    }

    @Test
    void ordinaryInsufficientBalanceIsNotCritical() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        List<LogCapture.Line> errors = captureErrors(() -> processor.process(
                context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CREATE_REQUESTED),
                create(UUID.randomUUID().toString())));

        assertTrue(errors.isEmpty(), "unexpected error log: " + errors);
    }

    private static List<LogCapture.Line> captureErrors(Runnable action) {
        try (LogCapture captured = LogCapture.start(AuditLogger.LOGGER_NAME, Level.INFO)) {
            action.run();
            return captured.lines(Level.ERROR);
        }
    }

    @Test
    void increasedReplyTakesUpdatedAtFromTheInjectedClock() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.increaseHold(hold.getId(), new BigDecimal("80.00"))).thenReturn(hold);

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_INCREASE_REQUESTED),
                new HoldCommand.Increase(hold.getId(), new BigDecimal("80.00")));

        JsonNode payload = mapper.readTree(appended().getPayload());
        assertEquals(NOW, Instant.parse(payload.get("updated_at").asText()));
    }

    @Test
    void releasedReplyTakesReleasedAtFromTheInjectedClock() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        hold.release(HoldReleaseReason.AUCTION_LOST, "user");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.releaseHold(hold.getId(), HoldReleaseReason.AUCTION_LOST)).thenReturn(hold);

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_RELEASE_REQUESTED),
                new HoldCommand.Release(hold.getId(), HoldReleaseReason.AUCTION_LOST));

        JsonNode payload = mapper.readTree(appended().getPayload());
        assertEquals(NOW, Instant.parse(payload.get("released_at").asText()));
        assertEquals("AUCTION_LOST", payload.get("release_reason").asText());
    }

    @Test
    void successWritesTheReplyAndSavesItInOneTransaction() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        CoinHoldEntity hold = hold(order);
        when(processedEvents.registerIfAbsent(eventId, "HOLD_CREATE_REQUESTED", PRODUCER)).thenReturn(1);
        when(holdService.createHold("s1", "c1", order, HoldOrderType.AUCTION_BID, new BigDecimal("50.00"), 60L,
                HoldPurchaseReference.NONE))
                .thenReturn(hold);

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED), create(order));

        OutboxMessage message = appended();
        assertEquals("HOLD_CREATED", message.getEventType());
        assertEquals("COIN_HOLD", message.getAggregateType());
        assertEquals(hold.getId().toString(), message.getAggregateId());
        assertEquals("s1:c1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals(eventId, payload.get("correlation_id").asText());
        assertEquals("PENDING", payload.get("status").asText());
        ArgumentCaptor<String> saved = ArgumentCaptor.forClass(String.class);
        verify(processedEvents).saveResultPayload(eq(eventId), saved.capture());
        assertEquals(StoredCommandReply.of(message), mapper.readValue(saved.getValue(), StoredCommandReply.class));
        verify(transactionManager, times(1)).commit(any());
        verify(transactionManager, never()).rollback(any());
    }

    @Test
    void redeliveredCommandResendsTheSavedReplyWithoutReprocessing() throws Exception {
        String eventId = UUID.randomUUID().toString();
        StoredCommandReply stored = new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_CREATED", "COIN_HOLD",
                UUID.randomUUID().toString(), "s1:c1", "{\"hold_id\":\"x\"}");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(eventId)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED),
                create(UUID.randomUUID().toString()));

        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
        verifyNoInteractions(holdService);
        verify(processedEvents, never()).saveResultPayload(anyString(), anyString());
    }

    @Test
    void businessRejectionRollsBackTheAttemptAndRecordsHoldRejectedInANewTransaction() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED), create(order));

        verify(transactionManager, times(1)).rollback(any());
        verify(transactionManager, times(1)).commit(any());
        verify(processedEvents, times(2)).registerIfAbsent(eventId, "HOLD_CREATE_REQUESTED", PRODUCER);
        OutboxMessage message = appended();
        assertEquals("HOLD_REJECTED", message.getEventType());
        assertEquals(order, message.getAggregateId());
        assertEquals("s1:c1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("INSUFFICIENT_BALANCE", payload.get("reason").asText());
        assertEquals(eventId, payload.get("correlation_id").asText());
        assertTrue(payload.get("hold_id").isNull());
        verify(processedEvents).saveResultPayload(eq(eventId), anyString());
    }

    @Test
    void negativeBalanceOnConfirmIsInsufficientBalanceKeyedByTheHoldOwner() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(hold.getId(), null)).thenThrow(new NegativeBalanceDebitException("negative"));
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                new HoldCommand.Confirm(hold.getId()));

        OutboxMessage message = appended();
        assertEquals("HOLD_REJECTED", message.getEventType());
        assertEquals(hold.getId().toString(), message.getAggregateId());
        assertEquals("s1:c1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("INSUFFICIENT_BALANCE", payload.get("reason").asText());
        assertEquals(hold.getId().toString(), payload.get("hold_id").asText());
    }

    // #453: the settlement reaches the hold service as Market sent it.
    @Test
    void aLosingBidConfirmPassesItsSettlementToTheHoldService() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(hold.getId(), AuctionSettlement.AUCTION_LOST)).thenReturn(hold);

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                new HoldCommand.Confirm(hold.getId(), AuctionSettlement.AUCTION_LOST));

        verify(holdService).confirmHold(hold.getId(), AuctionSettlement.AUCTION_LOST);
        assertEquals("HOLD_CONFIRMED", appended().getEventType());
    }

    @Test
    void aSettlementOnAHoldThatIsNotABidIsAnsweredWithInvalidOrderType() throws Exception {
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(hold.getId(), AuctionSettlement.AUCTION_LOST)).thenThrow(
                new InvalidHoldOrderTypeException(hold.getId(), HoldOrderType.DIRECT_PURCHASE));
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                new HoldCommand.Confirm(hold.getId(), AuctionSettlement.AUCTION_LOST));

        OutboxMessage message = appended();
        assertEquals("HOLD_REJECTED", message.getEventType());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("INVALID_ORDER_TYPE", payload.get("reason").asText());
        assertEquals(hold.getId().toString(), payload.get("hold_id").asText());
    }

    @Test
    void rejectionOfAMissingHoldIsKeyedByTheHoldId() {
        UUID missing = UUID.randomUUID();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(missing, null)).thenThrow(
                new ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException(missing));
        when(holdRepository.findById(missing)).thenReturn(Optional.empty());

        processor.process(context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                new HoldCommand.Confirm(missing));

        OutboxMessage message = appended();
        assertEquals(missing.toString(), message.getAggregateId());
        assertEquals(missing.toString(), message.getPartitionKey());
    }

    // HU103: an expired hold that the job has not released yet is answered like any non-PENDING one.
    @Test
    void anExpiredHoldIsAnsweredWithInvalidHoldStateAndNothingIsCommitted() throws Exception {
        String eventId = UUID.randomUUID().toString();
        CoinHoldEntity hold = hold(UUID.randomUUID().toString());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.confirmHold(hold.getId(), null))
                .thenThrow(new HoldExpiredException(hold.getId(), hold.getExpiresAt()));
        when(holdRepository.findById(hold.getId())).thenReturn(Optional.of(hold));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CONFIRM_REQUESTED),
                new HoldCommand.Confirm(hold.getId()));

        verify(transactionManager, times(1)).rollback(any());
        OutboxMessage message = appended();
        assertEquals("HOLD_REJECTED", message.getEventType());
        assertEquals("s1:c1", message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("INVALID_HOLD_STATE", payload.get("reason").asText());
        assertEquals("Coin hold already expired", payload.get("message").asText());
        assertEquals(hold.getId().toString(), payload.get("hold_id").asText());
        assertEquals(1, commands("confirm", "rejected", "invalid_hold_state"));
    }

    @Test
    void technicalFailurePropagatesWithoutAnyReply() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.releaseHold(any(), any())).thenThrow(new IllegalStateException("database down"));

        assertThrows(IllegalStateException.class, () -> processor.process(
                context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_RELEASE_REQUESTED),
                new HoldCommand.Release(UUID.randomUUID(),
                        ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason.AUCTION_LOST)));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void rejectionAlreadyResolvedByAnotherDeliveryResendsItsReply() throws Exception {
        String eventId = UUID.randomUUID().toString();
        StoredCommandReply stored = new StoredCommandReply(UUID.randomUUID().toString(), "HOLD_REJECTED", "COIN_HOLD",
                UUID.randomUUID().toString(), "s1:c1", "{}");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1, 0);
        when(processedEvents.findResultPayload(eventId)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED),
                create(UUID.randomUUID().toString()));

        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
    }

    @Test
    void createRejectedForInsufficientBalanceCallsRecordRejectedPurchase() {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 100);
        HoldCommand.Create create = new HoldCommand.Create("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                new BigDecimal("50.00"), 60L, reference);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InsufficientBalanceException(UUID.randomUUID(), BigDecimal.TEN));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED), create);

        verify(holdService).recordRejectedPurchase("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                new BigDecimal("50.00"), reference);
    }

    @Test
    void createRejectedForAnotherReasonDoesNotCallRecordRejectedPurchase() {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        HoldPurchaseReference reference = new HoldPurchaseReference("offer-1", 100);
        HoldCommand.Create create = new HoldCommand.Create("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                new BigDecimal("50.00"), 60L, reference);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new InvalidAmountException(BigDecimal.ZERO));

        processor.process(context(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED), create);

        verify(holdService, never()).recordRejectedPurchase(any(), any(), any(), any(), any(), any());
    }

    @Test
    void createRejectedByABrokenBalanceInvariantDoesNotCallRecordRejectedPurchase() throws Exception {
        String order = UUID.randomUUID().toString();
        HoldCommand.Create create = new HoldCommand.Create("s1", "c1", order, HoldOrderType.DIRECT_PURCHASE,
                new BigDecimal("50.00"), 60L, new HoldPurchaseReference("offer-1", 100));
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(holdService.createHold(any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new NegativeBalanceDebitException("reservedBalance exceeds totalBalance"));

        captureErrors(() -> processor.process(
                context(UUID.randomUUID().toString(), CoinHoldCommandType.HOLD_CREATE_REQUESTED), create));

        verify(holdService, never()).recordRejectedPurchase(any(), any(), any(), any(), any(), any());
        assertEquals("INSUFFICIENT_BALANCE", mapper.readTree(appended().getPayload()).get("reason").asText());
    }

    private OutboxMessage appended() {
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        return message.getValue();
    }

    private static HoldCommand.Create create(String order) {
        return new HoldCommand.Create("s1", "c1", order, HoldOrderType.AUCTION_BID, new BigDecimal("50.00"), 60L,
                HoldPurchaseReference.NONE);
    }

    private static HoldCommandContext context(String eventId, CoinHoldCommandType type) {
        return new HoldCommandContext(eventId, type, PRODUCER);
    }

    private static CoinHoldEntity hold(String order) {
        return CoinHoldEntity.create(new HoldOwner(UUID.randomUUID(), "s1", "c1"),
                new HoldOrder(order, HoldOrderType.AUCTION_BID, new BigDecimal("50.00")), NOW.plusSeconds(60),
                "user");
    }
}
