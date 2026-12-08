package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldEventType;
import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldReleasedPayload;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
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
 * Writes the life hold events to the common outbox, inside the caller's
 * transaction. Every event gets its own eventId; the partition key is the
 * hold's studentId:courseId. Instants are written as ISO-8601 text.
 */
public class LifeHoldEventWriter {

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
    public LifeHoldEventWriter(OutboxEventPort outboxPort, ObjectMapper objectMapper) {
        this.outbox = Objects.requireNonNull(outboxPort, "outbox");
        this.mapper = Objects.requireNonNull(objectMapper, "mapper").copy()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
    }

    /**
     * Appends LIFE_HOLD_RELEASED for a hold already RELEASED.
     * @param hold released hold
     * @param releasedAt instant of the release (UTC)
     */
    public void released(LifeHoldEntity hold, Instant releasedAt) {
        append(hold, LifeHoldEventType.LIFE_HOLD_RELEASED, new LifeHoldReleasedPayload(hold.getId(),
                hold.getStudentId(), hold.getCourseId(), hold.getChallengeId(), hold.getStatus(),
                hold.getReleaseReason(), releasedAt));
    }

    private void append(LifeHoldEntity hold, LifeHoldEventType eventType, Object payload) {
        outbox.append(OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AggregateTopicResolver.AGGREGATE_LIFE_HOLD)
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
            throw new IllegalStateException("Failed to serialize life hold event", e);
        }
    }
}
