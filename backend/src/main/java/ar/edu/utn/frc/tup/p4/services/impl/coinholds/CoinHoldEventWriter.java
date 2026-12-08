package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldExpiredPayload;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * Writes the coin hold events that do not answer a Market command to the
 * common outbox, inside the caller's transaction. Every event gets its own
 * eventId; the partition key is the hold's studentId:courseId. Instants are
 * written as ISO-8601 text.
 */
public class CoinHoldEventWriter {

    /** Separator of the studentId:courseId partition key. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Person 8's outbox, written in the caller's transaction. */
    private final OutboxEventPort outbox;
    /** Payload serializer, a copy of the shared bean that writes ISO dates. */
    private final ObjectMapper mapper;

    /**
     * Wires the collaborators.
     * @param outboxPort person 8's outbox
     * @param objectMapper payload serializer
     */
    public CoinHoldEventWriter(OutboxEventPort outboxPort, ObjectMapper objectMapper) {
        this.outbox = Objects.requireNonNull(outboxPort, "outbox");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper").copy()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * Appends HOLD_RELEASED for a hold already RELEASED by Accounting itself.
     * No command originated it, so correlationId is null
     * (AsyncAPI HoldReleasedPayload).
     * @param hold released hold
     * @param releasedAt instant of the release (UTC)
     */
    public void released(CoinHoldEntity hold, Instant releasedAt) {
        append(hold, CoinHoldEventType.HOLD_RELEASED, new HoldReleasedPayload(null, hold.getId(),
                hold.getStudentId(), hold.getCourseId(), hold.getOrderId(), hold.getOrderType(),
                hold.getAmount(), hold.getStatus(), hold.getReleaseReason(), releasedAt));
    }

    /**
     * Appends HOLD_EXPIRED for a hold already RELEASED by its TTL.
     * The job triggers it, so there is no correlationId (AsyncAPI HoldExpiredPayload).
     * @param hold released hold
     * @param expiredAt instant the job released it (UTC)
     */
    public void expired(CoinHoldEntity hold, Instant expiredAt) {
        append(hold, CoinHoldEventType.HOLD_EXPIRED, new HoldExpiredPayload(hold.getId(), hold.getStudentId(),
                hold.getCourseId(), hold.getOrderId(), hold.getOrderType(), hold.getAmount(), hold.getStatus(),
                hold.getReleaseReason(), hold.getExpiresAt(), expiredAt));
    }

    private void append(CoinHoldEntity hold, CoinHoldEventType eventType, Object payload) {
        outbox.append(OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AggregateTopicResolver.AGGREGATE_COIN_HOLD)
                .aggregateId(hold.getId().toString())
                .partitionKey(hold.getStudentId() + PARTITION_SEPARATOR + hold.getCourseId())
                .eventType(eventType.name())
                .payload(serialize(payload))
                .build());
    }

    private String serialize(Object payload) {
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize coin hold event", e);
        }
    }
}
