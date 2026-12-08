package ar.edu.utn.frc.tup.p4.services.impl.catalog;

import ar.edu.utn.frc.tup.p4.dtos.catalog.ParameterCatalogDeclaredPayload;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Queues the PARAMETER_CATALOG_DECLARED snapshot at every startup in the common
 * outbox (topic accounting.events, usual envelope and producer). The Kafka key
 * is the owner code. A changed list ships with the next deploy and restart.
 */
@Component
@ConditionalOnProperty(prefix = "app.catalog.publisher", name = "enabled", havingValue = "true")
public class ParameterCatalogPublisher {

    /** Event type of the snapshot. */
    public static final String EVENT_TYPE = OutboxEventPort.GLOBAL_CATALOG_EVENT_TYPE;

    /** Logger of the publisher. */
    private static final Logger LOGGER = LoggerFactory.getLogger(ParameterCatalogPublisher.class);

    /** Common outbox; it requires the caller's transaction. */
    private final OutboxEventPort outbox;
    /** Payload serializer; the shared bean writes snake_case. */
    private final ObjectMapper mapper;
    /** Opens the transaction the outbox demands. */
    private final TransactionTemplate transactions;

    /**
     * Wires the collaborators.
     * @param outboxPort common outbox
     * @param objectMapper shared mapper
     * @param transactionManager manager used to open the outbox transaction
     */
    public ParameterCatalogPublisher(OutboxEventPort outboxPort, ObjectMapper objectMapper,
                                     PlatformTransactionManager transactionManager) {
        this.outbox = outboxPort;
        this.mapper = objectMapper;
        this.transactions = new TransactionTemplate(transactionManager);
    }

    /**
     * Declares the catalog once the application is ready. A failure is only
     * logged: the snapshot is repeated at the next start.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void publishOnStartup() {
        try {
            publish();
        } catch (RuntimeException e) {
            LOGGER.warn("{} could not be queued; Backoffice keeps the previous catalog until the next "
                    + "start", EVENT_TYPE, e);
        }
    }

    /** Queues one snapshot in the outbox, in its own transaction. */
    public void publish() {
        OutboxMessage message = OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG)
                .aggregateId(ParameterCatalog.OWNER_MICROSERVICE)
                .partitionKey(ParameterCatalog.OWNER_MICROSERVICE)
                .eventType(EVENT_TYPE)
                .payload(serialize())
                .build();
        transactions.executeWithoutResult(status -> outbox.appendGlobal(message));
        LOGGER.info("{} queued: owner={}, catalog_version={}, parameters={}", EVENT_TYPE,
                ParameterCatalog.OWNER_MICROSERVICE, ParameterCatalog.CATALOG_VERSION,
                ParameterCatalog.declared().size());
    }

    private String serialize() {
        ParameterCatalogDeclaredPayload payload = new ParameterCatalogDeclaredPayload(
                ParameterCatalog.OWNER_MICROSERVICE, ParameterCatalog.CATALOG_VERSION,
                ParameterCatalog.declared());
        try {
            return mapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize " + EVENT_TYPE, e);
        }
    }
}
