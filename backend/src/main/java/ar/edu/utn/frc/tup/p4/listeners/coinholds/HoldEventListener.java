package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiryExtendCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedHoldCommandException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldCommandProcessor;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.HoldExpiryExtensionProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.Objects;

/**
 * Entry point of Market's hold commands on accounting.events, independent of Kafka.
 *
 * <p>The transport (persona 8) hands each envelope to {@link #onCommand} and
 * acknowledges the offset only after it returns. An
 * UnprocessableHoldEnvelopeException goes to the Dead Letter Topic; any other
 * exception is a technical failure to retry. Malformed data in a registrable
 * command is answered with HOLD_REJECTED/MALFORMED_COMMAND.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents the contract with the transport
public class HoldEventListener {

    /** Length of processed_events.source_service. */
    private static final int MAX_PRODUCER_LENGTH = 60;

    /** Transactions, idempotency and replies. */
    private final HoldCommandProcessor processor;
    /** HOLD_EXPIRY_EXTEND_REQUESTED, which acts on an order instead of one hold. */
    private final HoldExpiryExtensionProcessor expiryProcessor;
    /** Format validation of the payloads. */
    private final HoldCommandParser parser;

    /**
     * Wires the collaborators.
     * @param commandProcessor transactions, idempotency and replies
     * @param expiryExtensionProcessor expiration extension of the holds of an order
     * @param objectMapper reader of the raw JSON payload
     */
    public HoldEventListener(HoldCommandProcessor commandProcessor,
                             HoldExpiryExtensionProcessor expiryExtensionProcessor, ObjectMapper objectMapper) {
        this.processor = Objects.requireNonNull(commandProcessor, "processor");
        this.expiryProcessor = Objects.requireNonNull(expiryExtensionProcessor, "expiryProcessor");
        this.parser = new HoldCommandParser(objectMapper);
    }

    /**
     * Handles one hold command envelope from accounting.events.
     * @param envelope envelope as received from Market
     * @throws UnprocessableHoldEnvelopeException when it cannot be registered
     */
    public void onCommand(EventEnvelope envelope) {
        HoldCommandContext context = contextOf(envelope);
        if (context.commandType() == CoinHoldCommandType.HOLD_EXPIRY_EXTEND_REQUESTED) {
            onExpiryExtension(context, envelope.getPayload());
            return;
        }
        HoldCommand command;
        try {
            command = parser.parse(context, envelope.getPayload());
        } catch (MalformedHoldCommandException malformed) {
            rejectMalformed(context, malformed);
            return;
        }
        processor.process(context, command);
    }

    // An order-wide command: its own parse and its own reply, same transactions.
    private void onExpiryExtension(HoldCommandContext context, String payload) {
        HoldExpiryExtendCommand command;
        try {
            command = parser.parseExpiryExtension(context, payload);
        } catch (MalformedHoldCommandException malformed) {
            rejectMalformed(context, malformed);
            return;
        }
        expiryProcessor.process(context, command);
    }

    private void rejectMalformed(HoldCommandContext context, MalformedHoldCommandException malformed) {
        processor.reject(context, malformed.getTarget(), new HoldCommandRejectedException(
                HoldRejectionReason.MALFORMED_COMMAND, malformed.getMessage(), malformed));
    }

    private static HoldCommandContext contextOf(EventEnvelope envelope) {
        if (envelope == null) {
            throw new UnprocessableHoldEnvelopeException("Missing envelope");
        }
        CoinHoldCommandType type = CoinHoldCommandType.from(envelope.getEventType())
                .orElseThrow(() -> new UnprocessableHoldEnvelopeException(
                        "Unknown hold command event_type: " + envelope.getEventType()));
        if (!Uuids.isUuid(envelope.getEventId())) {
            throw new UnprocessableHoldEnvelopeException("event_id without UUID format");
        }
        String producer = envelope.getProducer();
        if (producer == null || producer.isBlank() || producer.length() > MAX_PRODUCER_LENGTH) {
            throw new UnprocessableHoldEnvelopeException("Missing or oversized producer");
        }
        return new HoldCommandContext(envelope.getEventId(), type, producer);
    }
}
