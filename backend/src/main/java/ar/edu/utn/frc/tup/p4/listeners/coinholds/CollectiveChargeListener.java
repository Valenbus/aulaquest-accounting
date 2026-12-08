package ar.edu.utn.frc.tup.p4.listeners.coinholds;

import ar.edu.utn.frc.tup.p4.shared.Uuids;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.dtos.messaging.EventEnvelope;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldCommandRejectedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.MalformedCollectiveChargeException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.UnprocessableHoldEnvelopeException;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeProcessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Objects;
import java.util.Optional;

/**
 * Entry point of the collective charge command on accounting.events, independent of Kafka.
 *
 * <p>The transport hands each envelope to {@link #onCommand} and acknowledges the offset only
 * after it returns. An {@link UnprocessableHoldEnvelopeException} goes to the Dead Letter Topic,
 * because such a command cannot even be registered for idempotency; any other exception is a
 * technical failure to retry. Malformed data in a registrable command is answered
 * COLLECTIVE_PURCHASE_REJECTED/MALFORMED_COMMAND, so Market learns instead of waiting. So is a
 * command that ran out of retries: see {@link #onRetriesExhausted}.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents the contract with the transport
public class CollectiveChargeListener {

    /** Length of processed_events.source_service. */
    private static final int MAX_PRODUCER_LENGTH = 60;

    /** Detail of the rejection after the retries: fixed, so the cause never reaches Market. */
    private static final String TECHNICAL_FAILURE_DETAIL = "The charge failed after its retries; nothing was charged";

    /** Transactions, idempotency and replies. */
    private final CollectiveChargeProcessor processor;

    /** Format validation of the payload. */
    private final CollectiveChargeCommandParser parser;

    /**
     * Wires the collaborators.
     * @param chargeProcessor transactions, idempotency and replies
     * @param objectMapper reader of the raw JSON payload
     */
    public CollectiveChargeListener(CollectiveChargeProcessor chargeProcessor, ObjectMapper objectMapper) {
        this.processor = Objects.requireNonNull(chargeProcessor, "processor");
        this.parser = new CollectiveChargeCommandParser(objectMapper);
    }

    /**
     * Handles one collective charge envelope from accounting.events.
     * @param envelope envelope as received from Market
     * @throws UnprocessableHoldEnvelopeException when it cannot be registered
     */
    public void onCommand(EventEnvelope envelope) {
        CollectiveChargeContext context = contextOf(envelope);
        CollectiveChargeCommand command;
        try {
            command = parser.parse(envelope.getPayload());
        } catch (MalformedCollectiveChargeException malformed) {
            // The order could not be read, so it travels null and the reply is keyed by the eventId.
            processor.reject(context, null, null, new HoldCommandRejectedException(
                    HoldRejectionReason.MALFORMED_COMMAND, malformed.getMessage(), malformed));
            return;
        }
        processor.process(context, command);
    }

    /**
     * Answers a command that ran out of retries and is already in the Dead Letter Topic, so the goal
     * does not wait forever. The batch is one transaction, so nothing was charged. If an attempt did
     * commit before the failure, the saved confirmation is resent instead of this rejection.
     * @param envelope envelope as received from Market
     */
    public void onRetriesExhausted(EventEnvelope envelope) {
        CollectiveChargeContext context = contextOf(envelope);
        Optional<CollectiveChargeCommand> command = readableCommand(envelope);
        processor.reject(context, command.map(CollectiveChargeCommand::orderId).orElse(null),
                command.map(CollectiveChargeCommand::courseCohortId).orElse(null),
                new HoldCommandRejectedException(HoldRejectionReason.TECHNICAL_FAILURE,
                        TECHNICAL_FAILURE_DETAIL, null));
    }

    // What failed may have been the answer to a malformed command: then the goal is unknown.
    private Optional<CollectiveChargeCommand> readableCommand(EventEnvelope envelope) {
        try {
            return Optional.of(parser.parse(envelope.getPayload()));
        } catch (MalformedCollectiveChargeException malformed) {
            return Optional.empty();
        }
    }

    private static CollectiveChargeContext contextOf(EventEnvelope envelope) {
        if (envelope == null) {
            throw new UnprocessableHoldEnvelopeException("Missing envelope");
        }
        if (!Uuids.isUuid(envelope.getEventId())) {
            throw new UnprocessableHoldEnvelopeException("event_id without UUID format");
        }
        String producer = envelope.getProducer();
        if (producer == null || producer.isBlank() || producer.length() > MAX_PRODUCER_LENGTH) {
            throw new UnprocessableHoldEnvelopeException("Missing or oversized producer");
        }
        return new CollectiveChargeContext(envelope.getEventId(), envelope.getEventType(), producer);
    }
}
