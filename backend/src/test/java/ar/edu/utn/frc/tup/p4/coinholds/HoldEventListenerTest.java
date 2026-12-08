package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionTarget;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.listeners.coinholds.HoldEventListener;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** Format validation of Market's hold commands on accounting.events, without Kafka or a DB. */
class HoldEventListenerTest {
    private static final String PRODUCER = "topic-09-marketplace";

    private final HoldCommandProcessor processor = mock(HoldCommandProcessor.class);
    private final HoldExpiryExtensionProcessor expiryProcessor = mock(HoldExpiryExtensionProcessor.class);
    private final HoldEventListener listener =
            new HoldEventListener(processor, expiryProcessor, new MappersConfig().objectMapper());

    @Test
    void wellFormedCreateReachesTheProcessor() {
        String eventId = uuid();
        String order = uuid();

        listener.onCommand(envelope(eventId, "HOLD_CREATE_REQUESTED", createPayload(order)));

        ArgumentCaptor<HoldCommand> command = ArgumentCaptor.forClass(HoldCommand.class);
        verify(processor).process(any(), command.capture());
        HoldCommand.Create create = (HoldCommand.Create) command.getValue();
        assertEquals(order, create.orderId());
        assertEquals(HoldOrderType.AUCTION_BID, create.orderType());
        assertEquals(new BigDecimal("1500.00"), create.amount());
        assertEquals(1800L, create.ttlSeconds());
    }

    @ParameterizedTest
    @ValueSource(strings = {"ord-1123", "not-a-uuid-at-all-and-longer-than-thirty-six-characters", "1-1-1-1-1", ""})
    void orderIdWithoutUuidFormatIsRejectedCleanlyKeyedByTheEventId(String orderId) {
        String eventId = uuid();

        listener.onCommand(envelope(eventId, "HOLD_CREATE_REQUESTED", createPayload(orderId)));

        verify(processor, never()).process(any(), any());
        HoldRejectionTarget target = rejectedWith(HoldRejectionReason.MALFORMED_COMMAND);
        assertEquals(eventId, target.aggregateId());
        assertEquals("stu-8821:crs-14", target.partitionKey());
        assertNull(target.holdId());
    }

    @Test
    void holdIdWithoutUuidFormatIsRejectedKeyedByTheEventId() {
        String eventId = uuid();

        listener.onCommand(envelope(eventId, "HOLD_CONFIRM_REQUESTED", "{\"hold_id\":\"h-9f21\"}"));

        HoldRejectionTarget target = rejectedWith(HoldRejectionReason.MALFORMED_COMMAND);
        assertEquals(eventId, target.aggregateId());
        assertNull(target.holdId());
    }

    @ParameterizedTest
    @ValueSource(strings = {"TTL_EXPIRED", "ACCOUNT_DEACTIVATED", "PURCHASE_REJECTED", "PURCHASE_NOT_COMPLETE", ""})
    void releaseReasonsMarketMayNotSendAreRejected(String reason) {
        String holdId = uuid();

        listener.onCommand(envelope(uuid(), "HOLD_RELEASE_REQUESTED",
                "{\"hold_id\":\"" + holdId + "\",\"release_reason\":\"" + reason + "\"}"));

        verify(processor, never()).process(any(), any());
        HoldRejectionTarget target = rejectedWith(HoldRejectionReason.MALFORMED_COMMAND);
        assertEquals(holdId, target.aggregateId());
        assertEquals(holdId, target.holdId());
    }

    @Test
    void marketReleaseReasonReachesTheProcessor() {
        UUID holdId = UUID.randomUUID();

        listener.onCommand(envelope(uuid(), "HOLD_RELEASE_REQUESTED",
                "{\"hold_id\":\"" + holdId + "\",\"release_reason\":\"AUCTION_CANCELLED\"}"));

        verify(processor).process(any(), org.mockito.ArgumentMatchers.eq(
                new HoldCommand.Release(holdId, HoldReleaseReason.AUCTION_CANCELLED)));
    }

    @Test
    void confirmIgnoresAnyAmountSentByMarket() {
        UUID holdId = UUID.randomUUID();

        listener.onCommand(envelope(uuid(), "HOLD_CONFIRM_REQUESTED",
                "{\"hold_id\":\"" + holdId + "\",\"amount\":1.00,\"order_type\":\"DIRECT_PURCHASE\"}"));

        verify(processor).process(any(), org.mockito.ArgumentMatchers.eq(new HoldCommand.Confirm(holdId)));
    }

    @Test
    void unreadableOrMissingPayloadIsMalformed() {
        listener.onCommand(envelope(uuid(), "HOLD_INCREASE_REQUESTED", "{not json"));
        listener.onCommand(envelope(uuid(), "HOLD_INCREASE_REQUESTED", null));

        verify(processor, never()).process(any(), any());
        verify(processor, org.mockito.Mockito.times(2)).reject(any(), any(), any());
    }

    @Test
    void missingAmountOrUnknownOrderTypeIsMalformed() {
        String order = uuid();
        listener.onCommand(envelope(uuid(), "HOLD_CREATE_REQUESTED",
                "{\"student_id\":\"s\",\"course_id\":\"c\",\"order_id\":\"" + order + "\",\"order_type\":\"AUCTION_BID\"}"));

        HoldRejectionTarget target = rejectedWith(HoldRejectionReason.MALFORMED_COMMAND);
        assertEquals(order, target.aggregateId());
    }

    @Test
    void unknownEventTypeGoesToTheDeadLetterTopic() {
        assertThrows(UnprocessableHoldEnvelopeException.class,
                () -> listener.onCommand(envelope(uuid(), "HOLD_CREATED", "{}")));
        verifyNoInteractions(processor);
    }

    @Test
    void eventIdThatCannotBeRegisteredGoesToTheDeadLetterTopic() {
        assertThrows(UnprocessableHoldEnvelopeException.class,
                () -> listener.onCommand(envelope("cmd-33a2", "HOLD_CONFIRM_REQUESTED", "{}")));
        verifyNoInteractions(processor);
    }

    @Test
    void missingProducerGoesToTheDeadLetterTopic() {
        EventEnvelope envelope = envelope(uuid(), "HOLD_CONFIRM_REQUESTED", "{}");
        envelope.setProducer(null);

        assertThrows(UnprocessableHoldEnvelopeException.class, () -> listener.onCommand(envelope));
        verifyNoInteractions(processor);
    }

    @Test
    void contextCarriesTheEnvelopeData() {
        String eventId = uuid();

        listener.onCommand(envelope(eventId, "HOLD_CREATE_REQUESTED", createPayload(uuid())));

        ArgumentCaptor<HoldCommandContext> context = ArgumentCaptor.forClass(HoldCommandContext.class);
        verify(processor).process(context.capture(), any());
        assertEquals(new HoldCommandContext(eventId, CoinHoldCommandType.HOLD_CREATE_REQUESTED, PRODUCER),
                context.getValue());
    }

    @Test
    void wellFormedExpiryExtensionReachesItsOwnProcessor() {
        String eventId = uuid();
        String order = uuid();

        listener.onCommand(envelope(eventId, "HOLD_EXPIRY_EXTEND_REQUESTED", "{\"order_id\":\"" + order
                + "\",\"course_id\":\"crs-14\",\"new_expires_at\":\"2026-10-20T15:30:00Z\"}"));

        verify(expiryProcessor).process(
                new HoldCommandContext(eventId, CoinHoldCommandType.HOLD_EXPIRY_EXTEND_REQUESTED, PRODUCER),
                new HoldExpiryExtendCommand("crs-14", order, Instant.parse("2026-10-20T15:30:00Z")));
        verifyNoInteractions(processor);
    }

    @Test
    void malformedExpiryExtensionIsRejectedKeyedByCourseAndOrder() {
        String order = uuid();

        listener.onCommand(envelope(uuid(), "HOLD_EXPIRY_EXTEND_REQUESTED",
                "{\"order_id\":\"" + order + "\",\"course_id\":\"crs-14\",\"new_expires_at\":\"tomorrow\"}"));

        HoldRejectionTarget target = rejectedWith(HoldRejectionReason.MALFORMED_COMMAND);
        assertEquals(new HoldRejectionTarget(null, order, "crs-14:" + order), target);
        verifyNoInteractions(expiryProcessor);
    }

    private HoldRejectionTarget rejectedWith(HoldRejectionReason reason) {
        ArgumentCaptor<HoldRejectionTarget> target = ArgumentCaptor.forClass(HoldRejectionTarget.class);
        ArgumentCaptor<HoldCommandRejectedException> rejection =
                ArgumentCaptor.forClass(HoldCommandRejectedException.class);
        verify(processor).reject(any(), target.capture(), rejection.capture());
        assertEquals(reason, rejection.getValue().getReason());
        return target.getValue();
    }

    private static String createPayload(String orderId) {
        return "{\"student_id\":\"stu-8821\",\"course_id\":\"crs-14\",\"order_id\":\"" + orderId
                + "\",\"order_type\":\"AUCTION_BID\",\"amount\":1500.00,\"ttl_seconds\":1800}";
    }

    private static EventEnvelope envelope(String eventId, String eventType, String payload) {
        return EventEnvelope.builder().eventId(eventId).eventType(eventType).producer(PRODUCER)
                .payload(payload).build();
    }

    private static String uuid() {
        return UUID.randomUUID().toString();
    }
}
