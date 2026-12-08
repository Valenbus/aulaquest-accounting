package ar.edu.utn.frc.tup.p4.services.messaging;

import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.configs.TraceContext;
import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Implementacion por defecto del contrato de outbox.
 * Inserta la fila con publishedAt nulo, que es lo que la marca pendiente
 * para el relay, y con la traza vigente para que el mensaje la lleve.
 */
@Component
@RequiredArgsConstructor
@Slf4j
public class OutboxEventWriter implements OutboxEventPort {

    /** Filas afectadas cuando la respuesta ya se habia purgado y se reinserto. */
    private static final int REINSERTED = 1;

    /** Filas afectadas cuando la respuesta seguia en la tabla y se rearmo. */
    private static final int REARMED = 2;

    /** Acceso Spring Data a la tabla de outbox. */
    private final JpaOutboxEventRepository outboxRepository;

    /** Tabla de ruteo, para rechazar eventos sin destino antes de guardarlos. */
    private final TopicResolver topicResolver;

    /** Despierta al relay al confirmar; sin scheduler no existe. */
    private final ObjectProvider<OutboxRelayTrigger> relayTrigger;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void append(OutboxMessage message) {
        if (isGlobalCatalog(message)) {
            throw new IllegalArgumentException("The global parameter catalog must use appendGlobal");
        }
        topicResolver.resolve(message.getAggregateType(), message.getEventType());
        OutboxEventEntity row = OutboxEventEntity.builder()
                .eventId(message.getEventId())
                // The organization of the work that writes the row: never a default one.
                .organizationId(OrganizationContext.require())
                .aggregateType(message.getAggregateType())
                .aggregateId(message.getAggregateId())
                .partitionKey(message.getPartitionKey())
                .eventType(message.getEventType())
                .payload(message.getPayload())
                .traceparent(TraceContext.current().orElse(null))
                .publishedAt(null)
                .createdUser(SystemActor.systemUserId())
                .lastUpdatedUser(SystemActor.systemUserId())
                .isActive(Boolean.TRUE)
                .build();
        outboxRepository.save(row);
        publishAfterCommit();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void appendGlobal(OutboxMessage message) {
        if (!isGlobalCatalog(message)) {
            throw new IllegalArgumentException("Only the parameter catalog can be published globally");
        }
        topicResolver.resolve(message.getAggregateType(), message.getEventType());
        OutboxEventEntity row = OutboxEventEntity.builder()
                .eventId(message.getEventId())
                .organizationId(null)
                .aggregateType(message.getAggregateType())
                .aggregateId(message.getAggregateId())
                .partitionKey(message.getPartitionKey())
                .eventType(message.getEventType())
                .payload(message.getPayload())
                .traceparent(TraceContext.current().orElse(null))
                .publishedAt(null)
                .createdUser(SystemActor.systemUserId())
                .lastUpdatedUser(SystemActor.systemUserId())
                .isActive(Boolean.TRUE)
                .build();
        outboxRepository.save(row);
        publishAfterCommit();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void resend(OutboxMessage message) {
        if (isGlobalCatalog(message)) {
            throw new IllegalArgumentException("The global parameter catalog cannot be resent as a reply");
        }
        topicResolver.resolve(message.getAggregateType(), message.getEventType());
        int affected = outboxRepository.rearmOrReinsert(OutboxEventEntity.builder()
                .eventId(message.getEventId())
                .organizationId(OrganizationContext.require())
                .aggregateType(message.getAggregateType())
                .aggregateId(message.getAggregateId())
                .partitionKey(message.getPartitionKey())
                .eventType(message.getEventType())
                .payload(message.getPayload())
                .traceparent(TraceContext.current().orElse(null))
                .build());
        publishAfterCommit();
        if (affected == REINSERTED) {
            log.info("Reenvio de {} {}: la fila ya se habia purgado y se reinserto con el mismo eventId",
                    message.getEventType(), message.getEventId());
        } else if (affected == REARMED) {
            log.info("Reenvio de {} {}: la fila ya publicada queda pendiente para que el relay la reenvie",
                    message.getEventType(), message.getEventId());
        } else {
            log.info("Reenvio de {} {}: la fila sigue pendiente, el relay todavia no la publico",
                    message.getEventType(), message.getEventId());
        }
    }

    // La fila sale apenas confirma la transaccion, no en la corrida siguiente
    // del relay (tpi-market#358). Si se revierte, no pasa nada.
    private void publishAfterCommit() {
        relayTrigger.ifAvailable(OutboxRelayTrigger::publishAfterCommit);
    }

    private static boolean isGlobalCatalog(OutboxMessage message) {
        return AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG.equals(message.getAggregateType())
                && GLOBAL_CATALOG_EVENT_TYPE.equals(message.getEventType());
    }
}
