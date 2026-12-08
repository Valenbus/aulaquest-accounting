package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.util.Objects;

/**
 * Envelope data of one incoming hold command, needed for idempotency and correlation.
 * @param eventId command eventId, already checked to have UUID format; also the correlationId of the reply
 * @param commandType command type of the envelope
 * @param producer service that published the command
 * @param transport how the command arrived, a tag of the command metric
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldCommandContext(String eventId, CoinHoldCommandType commandType, String producer,
                                 Transport transport) {

    /** How a hold command reached Accounting. */
    public enum Transport {
        /** accounting.events, the default of every command. */
        KAFKA,
        /** The synchronous direct-purchase endpoints. */
        HTTP
    }

    /** Rejects missing data; format checks belong to the listener. */
    public HoldCommandContext {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(commandType, "commandType");
        Objects.requireNonNull(producer, "producer");
        Objects.requireNonNull(transport, "transport");
    }

    /**
     * A command that arrived through Kafka.
     * @param commandEventId command eventId
     * @param type command type of the envelope
     * @param publisher service that published the command
     */
    public HoldCommandContext(String commandEventId, CoinHoldCommandType type, String publisher) {
        this(commandEventId, type, publisher, Transport.KAFKA);
    }
}
