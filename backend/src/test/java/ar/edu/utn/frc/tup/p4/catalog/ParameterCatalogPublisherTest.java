package ar.edu.utn.frc.tup.p4.catalog;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.messaging.OutboxEventEntity;
import ar.edu.utn.frc.tup.p4.repositories.messaging.JpaOutboxEventRepository;
import ar.edu.utn.frc.tup.p4.services.catalog.ParameterCatalog;
import ar.edu.utn.frc.tup.p4.services.impl.catalog.ParameterCatalogPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.EventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.KafkaEventPublisher;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.MessagingProperties;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxPublicationRecorder;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelay;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxRelayLock;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import javax.sql.DataSource;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.data.domain.Pageable;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.transaction.PlatformTransactionManager;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The PARAMETER_CATALOG_DECLARED snapshot that Accounting queues and the relay publishes. */
class ParameterCatalogPublisherTest {

    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final ParameterCatalogPublisher publisher = new ParameterCatalogPublisher(outbox, mapper,
            mock(PlatformTransactionManager.class));

    private OutboxMessage queued() {
        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        publisher.publish();
        verify(outbox).appendGlobal(captor.capture());
        return captor.getValue();
    }

    @Test
    @DisplayName("The message is routed to accounting.events with the owner code as Kafka key")
    void keyAndRoutingAreTheOwnerCode() {
        OutboxMessage message = queued();

        assertEquals("T08_ACCOUNTING", message.getPartitionKey());
        assertEquals("PARAMETER_CATALOG_DECLARED", message.getEventType());
        assertEquals(AggregateTopicResolver.AGGREGATE_PARAMETER_CATALOG, message.getAggregateType());
        assertEquals("accounting.events",
                new AggregateTopicResolver().resolve(message.getAggregateType(), message.getEventType()));
        assertEquals(message.getEventId(), UUID.fromString(message.getEventId()).toString());
    }

    @Test
    @DisplayName("The snapshot is queued without an organization scope")
    void snapshotIsQueuedWithoutAnOrganizationScope() {
        org.mockito.Mockito.doAnswer(invocation -> {
            assertTrue(OrganizationContext.current().isEmpty());
            return null;
        }).when(outbox).appendGlobal(any(OutboxMessage.class));

        publisher.publish();

        verify(outbox).appendGlobal(any(OutboxMessage.class));
    }

    @Test
    @DisplayName("The payload is snake_case with the owner, the version and the three t08.holds keys")
    void payloadFollowsTheContract() throws Exception {
        JsonNode payload = mapper.readTree(queued().getPayload());

        assertEquals("T08_ACCOUNTING", payload.get("owner_microservice").asText());
        assertEquals(ParameterCatalog.CATALOG_VERSION, payload.get("catalog_version").asLong());
        assertEquals(3, payload.size());
        JsonNode first = payload.get("parameters").get(0);
        assertEquals(4, payload.get("parameters").size());
        assertEquals("t08.holds.direct_purchase_ttl_seconds", first.get("param_key").asText());
        assertEquals("SYSTEM", first.get("parameter_type").asText());
        assertEquals("ORGANIZATION", first.get("scope").asText(), "configured per organization, never platform");
        assertEquals("INTEGER", first.get("value_type").asText());
        assertEquals(300, first.get("default_value").asInt());
        assertEquals(60, first.get("validation_rules").get("min").asInt());
        assertEquals(86_400, first.get("validation_rules").get("max").asInt());
        assertEquals("READY", first.get("readiness").asText());
    }

    @Test
    @DisplayName("The relay publishes the envelope with a null organization and the owner as Kafka key")
    @SuppressWarnings("unchecked")
    void relayPublishesTheEnvelopeTheContractAsks() throws Exception {
        OutboxMessage message = queued();
        OutboxEventEntity row = OutboxEventEntity.builder()
                .id(1L)
                .eventId(message.getEventId())
                .organizationId(null)
                .aggregateType(message.getAggregateType())
                .aggregateId(message.getAggregateId())
                .partitionKey(message.getPartitionKey())
                .eventType(message.getEventType())
                .payload(message.getPayload())
                .createdDatetime(Instant.parse("2026-10-27T12:00:00Z"))
                .build();
        JpaOutboxEventRepository repository = mock(JpaOutboxEventRepository.class);
        when(repository.findPendingAfter(anyLong(), any(Pageable.class))).thenReturn(List.of(row), List.of());
        KafkaTemplate<String, String> kafka = mock(KafkaTemplate.class);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(new CompletableFuture<SendResult<String, String>>());
        CompletableFuture<SendResult<String, String>> acked = CompletableFuture.completedFuture(null);
        when(kafka.send(any(ProducerRecord.class))).thenReturn(acked);
        ObjectProvider<EventPublisher> transport = mock(ObjectProvider.class);
        when(transport.getIfAvailable()).thenReturn(new KafkaEventPublisher(kafka, mapper));
        OutboxRelay relay = new OutboxRelay(repository, new AggregateTopicResolver(), transport,
                mock(OutboxPublicationRecorder.class), new MessagingProperties(), heldLock(),
                new MessagingMetrics(new SimpleMeterRegistry()));

        assertEquals(1, relay.publishPending());

        ArgumentCaptor<ProducerRecord<String, String>> sent = ArgumentCaptor.forClass(ProducerRecord.class);
        verify(kafka).send(sent.capture());
        assertEquals("accounting.events", sent.getValue().topic());
        assertEquals("T08_ACCOUNTING", sent.getValue().key());
        JsonNode json = mapper.readTree(sent.getValue().value());
        assertEquals(List.of("event_id", "event_type", "event_version", "timestamp", "producer", "payload",
                "organization_id"), json.properties().stream().map(java.util.Map.Entry::getKey).toList());
        // contratos-kafka v13: a global event carries the field as null, never omits it.
        assertTrue(json.get("organization_id").isNull());
        assertNull(sent.getValue().headers().lastHeader("organization_id"));
        assertEquals("PARAMETER_CATALOG_DECLARED", json.get("event_type").asText());
        assertTrue(json.get("event_version").isInt());
        assertEquals(1, json.get("event_version").asInt());
        assertEquals("tema-08-accounting-service", json.get("producer").asText());
        assertEquals("2026-10-27T12:00:00Z", json.get("timestamp").asText());
        assertEquals("T08_ACCOUNTING", json.get("payload").get("owner_microservice").asText());
        assertTrue(json.get("payload").get("parameters").isArray());
    }

    private static OutboxRelayLock heldLock() throws Exception {
        DataSource dataSource = mock(DataSource.class);
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(dataSource.getConnection()).thenReturn(connection);
        when(connection.prepareStatement(any(String.class))).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getInt(1)).thenReturn(1);
        return new OutboxRelayLock(dataSource);
    }

    @Test
    @DisplayName("Every startup queues a new event id")
    void everySnapshotHasItsOwnEventId() {
        publisher.publish();
        publisher.publish();

        ArgumentCaptor<OutboxMessage> captor = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox, times(2)).appendGlobal(captor.capture());
        assertNotEquals(captor.getAllValues().get(0).getEventId(), captor.getAllValues().get(1).getEventId());
    }

    @Test
    @DisplayName("A failing outbox never stops the startup")
    void startupSwallowsFailures() {
        doThrow(new IllegalStateException("db down")).when(outbox).appendGlobal(any());

        assertDoesNotThrow(publisher::publishOnStartup);
    }

    @Test
    @DisplayName("The publisher exists only with app.catalog.publisher.enabled=true")
    void flagGuardsTheBean() {
        ApplicationContextRunner runner = new ApplicationContextRunner()
                .withBean(OutboxEventPort.class, () -> outbox)
                .withBean(ObjectMapper.class, () -> mapper)
                .withBean(PlatformTransactionManager.class, () -> mock(PlatformTransactionManager.class))
                .withUserConfiguration(ParameterCatalogPublisher.class);

        runner.run(context -> assertTrue(context.getBeansOfType(ParameterCatalogPublisher.class).isEmpty()));
        runner.withPropertyValues("app.catalog.publisher.enabled=false")
                .run(context -> assertTrue(context.getBeansOfType(ParameterCatalogPublisher.class).isEmpty()));
        runner.withPropertyValues("app.catalog.publisher.enabled=true")
                .run(context -> assertEquals(1, context.getBeansOfType(ParameterCatalogPublisher.class).size()));
    }
}
