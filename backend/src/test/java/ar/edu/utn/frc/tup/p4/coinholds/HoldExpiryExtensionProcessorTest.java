package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldExpiryExtensionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldMetrics;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.CommandReplyProcessor;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.StoredCommandReply;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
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
 * HOLD_EXPIRY_EXTEND_REQUESTED over the real CommandReplyProcessor: the reply lists the
 * extended holds and is keyed by order, and a rejection follows the other commands.
 */
class HoldExpiryExtensionProcessorTest {
    private static final String PRODUCER = "topic-09-marketplace";
    private static final String COURSE = "c1";
    private static final Instant NOW = Instant.parse("2026-10-16T12:00:00Z");
    private static final Instant LATER = NOW.plusSeconds(3600);

    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final HoldExpiryExtensionService extensionService = mock(HoldExpiryExtensionService.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private HoldExpiryExtensionProcessor processor;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.saveResultPayload(anyString(), anyString())).thenReturn(1);
        CoinHoldMetrics metrics = new CoinHoldMetrics(registry);
        AuditLogger audit = new AuditLogger();
        HoldCommandProcessor commands = new HoldCommandProcessor(new CommandReplyProcessor(transactionManager,
                processedEvents, outbox, mapper), mock(HoldTransactionService.class), mock(CoinHoldRepository.class),
                mapper, Clock.fixed(NOW, ZoneOffset.UTC), audit, metrics);
        processor = new HoldExpiryExtensionProcessor(commands, extensionService, mapper, audit, metrics);
    }

    @Test
    void extensionRepliesWithTheExtendedHoldsKeyedByCourseAndOrder() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        CoinHoldEntity first = hold(order);
        CoinHoldEntity second = hold(order);
        when(processedEvents.registerIfAbsent(eventId, "HOLD_EXPIRY_EXTEND_REQUESTED", PRODUCER)).thenReturn(1);
        when(extensionService.extendExpiry(COURSE, order, LATER)).thenReturn(List.of(first, second));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(eventId), new HoldExpiryExtendCommand(COURSE, order, LATER));

            Map<String, String> fields = AuditLogCapture.fields(captured.lines("HOLD_EXPIRY_EXTEND").get(0));
            assertEquals("SUCCESS", fields.get("result"));
            assertEquals(PRODUCER, fields.get("actor"));
            assertEquals(order, fields.get("reference"));
            assertEquals(eventId, fields.get("eventId"));
            assertEquals("HOLDS_EXPIRY_EXTENDED", fields.get("reply"));
            assertEquals("2", fields.get("holds"));
        }
        OutboxMessage message = appended();
        assertEquals("HOLDS_EXPIRY_EXTENDED", message.getEventType());
        assertEquals("COIN_HOLD", message.getAggregateType());
        assertEquals(order, message.getAggregateId());
        assertEquals(COURSE + ":" + order, message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals(eventId, payload.get("correlation_id").asText());
        assertEquals(order, payload.get("order_id").asText());
        assertEquals(first.getId().toString(), payload.get("extended_hold_ids").get(0).asText());
        assertEquals(second.getId().toString(), payload.get("extended_hold_ids").get(1).asText());
        verify(processedEvents).saveResultPayload(eq(eventId), anyString());
        verify(transactionManager, times(1)).commit(any());
        verify(transactionManager, never()).rollback(any());
        assertEquals(1, commands("applied", "none"));
    }

    // Nothing to extend is still an answer, not a rejection.
    @Test
    void anOrderWithoutPendingHoldsRepliesWithAnEmptyList() throws Exception {
        String order = UUID.randomUUID().toString();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(extensionService.extendExpiry(COURSE, order, LATER)).thenReturn(List.of());

        processor.process(context(UUID.randomUUID().toString()), new HoldExpiryExtendCommand(COURSE, order, LATER));

        OutboxMessage message = appended();
        assertEquals("HOLDS_EXPIRY_EXTENDED", message.getEventType());
        assertTrue(mapper.readTree(message.getPayload()).get("extended_hold_ids").isEmpty());
    }

    @Test
    void aShorteningIsRejectedAsInvalidTtlKeyedByCourseAndOrderAfterRollingBack() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(extensionService.extendExpiry(COURSE, order, LATER))
                .thenThrow(new InvalidHoldExpirationException(LATER, "An expiration extension cannot shorten a hold"));

        try (AuditLogCapture captured = AuditLogCapture.start()) {
            processor.process(context(eventId), new HoldExpiryExtendCommand(COURSE, order, LATER));

            Map<String, String> fields = AuditLogCapture.fields(captured.lines("HOLD_EXPIRY_EXTEND").get(0));
            assertEquals("REJECTED", fields.get("result"));
            assertEquals("INVALID_TTL", fields.get("reason"));
        }
        verify(transactionManager, times(1)).rollback(any());
        verify(transactionManager, times(1)).commit(any());
        OutboxMessage message = appended();
        assertEquals("HOLD_REJECTED", message.getEventType());
        assertEquals(order, message.getAggregateId());
        assertEquals(COURSE + ":" + order, message.getPartitionKey());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("INVALID_TTL", payload.get("reason").asText());
        assertEquals(eventId, payload.get("correlation_id").asText());
        assertTrue(payload.get("hold_id").isNull());
        assertEquals(1, commands("rejected", "invalid_ttl"));
    }

    @Test
    void redeliveredExtensionResendsTheSavedReplyWithoutExtendingAgain() throws Exception {
        String eventId = UUID.randomUUID().toString();
        String order = UUID.randomUUID().toString();
        StoredCommandReply stored = new StoredCommandReply(UUID.randomUUID().toString(), "HOLDS_EXPIRY_EXTENDED",
                "COIN_HOLD", order, order, "{\"extended_hold_ids\":[]}");
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(0);
        when(processedEvents.findResultPayload(eventId)).thenReturn(Optional.of(mapper.writeValueAsString(stored)));

        processor.process(context(eventId), new HoldExpiryExtendCommand(COURSE, order, LATER));

        verify(outbox).resend(stored.toMessage());
        verify(outbox, never()).append(any());
        verifyNoInteractions(extensionService);
        assertEquals(1, commands("duplicate", "none"));
    }

    @Test
    void technicalFailurePropagatesWithoutAnyReply() {
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        when(extensionService.extendExpiry(any(), any(), any())).thenThrow(new IllegalStateException("database down"));
        HoldExpiryExtendCommand command = new HoldExpiryExtendCommand(COURSE, UUID.randomUUID().toString(), LATER);
        HoldCommandContext context = context(UUID.randomUUID().toString());

        assertThrows(IllegalStateException.class, () -> processor.process(context, command));

        verify(transactionManager).rollback(any());
        verify(transactionManager, never()).commit(any());
        verifyNoInteractions(outbox);
    }

    private double commands(String result, String reason) {
        return registry.get(CoinHoldMetrics.COMMANDS).tag("command", "expiry_extend").tag("transport", "kafka")
                .tag("result", result)
                .tag("reason", reason).counter().count();
    }

    private OutboxMessage appended() {
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        return message.getValue();
    }

    private static HoldCommandContext context(String eventId) {
        return new HoldCommandContext(eventId, CoinHoldCommandType.HOLD_EXPIRY_EXTEND_REQUESTED, PRODUCER);
    }

    private static CoinHoldEntity hold(String order) {
        return CoinHoldEntity.create(new HoldOwner(UUID.randomUUID(), UUID.randomUUID().toString(), COURSE),
                new HoldOrder(order, HoldOrderType.AUCTION_BID, new BigDecimal("50.00")), NOW.plusSeconds(60),
                "user");
    }
}
