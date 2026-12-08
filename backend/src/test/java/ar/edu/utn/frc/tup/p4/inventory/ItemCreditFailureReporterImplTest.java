package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.ItemCreditFailureReporterImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryEventIds;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryMetrics;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.BooleanNode;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Writes ITEM_CREDIT_FAILED in a transaction of its own, once per incoming message. */
class ItemCreditFailureReporterImplTest {

    private static final String EVENT = "evt-1";
    private static final String PRODUCER = "market-service";
    private static final String TYPE = "ITEM_CREDIT_FAILED";
    private static final String INCOMING = "ITEM_CONFIRMED";

    private final PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    private final ProcessedEventRepository idempotency = mock(ProcessedEventRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final InventoryAccountPort accounts = mock(InventoryAccountPort.class);
    private final InventoryItemRepository items = mock(InventoryItemRepository.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final MeterRegistry registry = new SimpleMeterRegistry();
    private final ItemCreditFailureReporterImpl reporter = new ItemCreditFailureReporterImpl(transactions,
            idempotency, outbox, mapper, new AuditLogger(), new InventoryMetrics(registry), accounts, items);

    private final ItemConfirmed confirmed = new ItemConfirmed("stu-1", "crs-1", "ord-7", "cat-42", "Escudo",
            "SHIELD", "ABSORB_FAILURE", 2, "ALL", null, null, null, null, null, BooleanNode.TRUE);
    private final String answerId = InventoryEventIds.of(TYPE, EVENT);

    @BeforeEach
    void theIncomingMessageIsNew() {
        when(idempotency.registerIfAbsent(EVENT, INCOMING, PRODUCER)).thenReturn(1);
    }

    @Test
    @DisplayName("the answer goes to the outbox with its own event id and the contract payload")
    void writesTheAnswer() throws Exception {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_INACTIVE);

        ArgumentCaptor<OutboxMessage> written = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(written.capture());
        OutboxMessage message = written.getValue();
        assertEquals(answerId, message.getEventId());
        assertEquals("INVENTORY_ITEM", message.getAggregateType());
        assertEquals("ord-7", message.getAggregateId());
        assertEquals("stu-1:crs-1", message.getPartitionKey());
        assertEquals(TYPE, message.getEventType());
        JsonNode payload = mapper.readTree(message.getPayload());
        assertEquals("stu-1", payload.get("student_id").asText());
        assertEquals("crs-1", payload.get("course_id").asText());
        assertEquals("ord-7", payload.get("source_reference_id").asText());
        assertEquals("ACCOUNT_INACTIVE", payload.get("reason").asText());
        assertTrue(payload.get("message").asText().contains("inactive"));
    }

    @Test
    @DisplayName("the incoming event id is registered first, and the answer gets an id derived from it (#521)")
    void theIncomingIdIsRegisteredAndTheAnswerIdIsDerived() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_NOT_FOUND);

        InOrder order = inOrder(idempotency);
        order.verify(idempotency).registerIfAbsent(EVENT, INCOMING, PRODUCER);
        order.verify(idempotency).registerIfAbsent(answerId, TYPE, PRODUCER);
    }

    @Test
    @DisplayName("a message already registered is not answered again, so a redelivery never flips the answer (#521)")
    void anIncomingMessageAlreadyRegisteredIsNotAnswered() {
        when(idempotency.registerIfAbsent(EVENT, INCOMING, PRODUCER)).thenReturn(0);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_INACTIVE);

        verify(idempotency, never()).registerIfAbsent(answerId, TYPE, PRODUCER);
        verify(outbox, never()).append(any());
    }

    @Test
    @DisplayName("an order already credited with another item is answered with ORDER_ITEM_MISMATCH (#521)")
    void anOrderWithAnotherItemIsAnswered() throws Exception {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.ORDER_ITEM_MISMATCH);

        ArgumentCaptor<OutboxMessage> written = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(written.capture());
        JsonNode payload = mapper.readTree(written.getValue().getPayload());
        assertEquals("ORDER_ITEM_MISMATCH", payload.get("reason").asText());
        assertTrue(payload.get("message").asText().contains("another item"));
    }

    @Test
    @DisplayName("a redelivery of the same message answers once")
    void aRedeliveryAnswersOnce() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(0);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.ACCOUNT_NOT_FOUND);

        verify(outbox, never()).append(any());
    }

    @Test
    @DisplayName("it runs in a new transaction, apart from the credit that failed")
    void runsInANewTransaction() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);

        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactions).getTransaction(definition.capture());
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW, definition.getValue().getPropagationBehavior());
    }

    @Test
    @DisplayName("it leaves one rejected audit line with the reason, the order and the event")
    void leavesAnAuditLine() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.UNSUPPORTED_ITEM_MODE);
            logged = captured.lines("ITEM_CREDITED");
        }

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("UNSUPPORTED_ITEM_MODE", fields.get("reason"));
        assertEquals("ord-7", fields.get("reference"));
        assertEquals(EVENT, fields.get("eventId"));
    }

    @Test
    @DisplayName("it counts one rejected credit")
    void countsARejectedCredit() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);

        double rejected = registry.find(InventoryMetrics.CREDIT).counters().stream()
                .filter(counter -> "rejected".equalsIgnoreCase(counter.getId().getTag("result")))
                .mapToDouble(counter -> counter.count()).sum();
        assertEquals(1.0, rejected);
    }

    @Test
    @DisplayName("a redelivery leaves no audit line and no count")
    void aRedeliveryLeavesNoTrace() {
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(0);

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            reporter.report(EVENT, INCOMING, PRODUCER, confirmed, ItemCreditFailureReason.INVALID_ITEM);
            logged = captured.lines("ITEM_CREDITED");
        }

        assertTrue(logged.isEmpty());
        double counted = registry.find(InventoryMetrics.CREDIT).counters().stream()
                .mapToDouble(counter -> counter.count()).sum();
        assertEquals(0.0, counted);
    }

    @Test
    @DisplayName("TECHNICAL_FAILURE: answers when the order is not credited, and leaves the event id free")
    void technicalFailureAnswersWhenNotCredited() throws Exception {
        UUID accountId = UUID.randomUUID();
        InventoryAccountHandle account = mock(InventoryAccountHandle.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accounts.findOptionalByKey("stu-1", "crs-1")).thenReturn(Optional.of(account));
        when(items.lockByAccountIdAndOrderId(accountId, "ord-7")).thenReturn(Optional.empty());
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.reportTechnicalFailure(EVENT, PRODUCER, confirmed);

        ArgumentCaptor<OutboxMessage> written = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(written.capture());
        assertEquals(answerId, written.getValue().getEventId());
        JsonNode payload = mapper.readTree(written.getValue().getPayload());
        assertEquals("TECHNICAL_FAILURE", payload.get("reason").asText());
        assertTrue(payload.get("message").asText().contains("nothing was credited"));
        verify(idempotency, never()).registerIfAbsent(EVENT, "ITEM_CONFIRMED", PRODUCER);
    }

    @Test
    @DisplayName("TECHNICAL_FAILURE: an account that does not exist leaves the order uncredited, so it answers")
    void technicalFailureWithoutAccountAnswers() {
        when(accounts.findOptionalByKey("stu-1", "crs-1")).thenReturn(Optional.empty());
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(1);

        reporter.reportTechnicalFailure(EVENT, PRODUCER, confirmed);

        verify(outbox).append(any());
    }

    @Test
    @DisplayName("TECHNICAL_FAILURE: an order already credited (or revoked) is not answered")
    void technicalFailureSkipsACreditedOrder() {
        UUID accountId = UUID.randomUUID();
        InventoryAccountHandle account = mock(InventoryAccountHandle.class);
        when(account.getAccountId()).thenReturn(accountId);
        when(accounts.findOptionalByKey("stu-1", "crs-1")).thenReturn(Optional.of(account));
        when(items.lockByAccountIdAndOrderId(accountId, "ord-7"))
                .thenReturn(Optional.of(mock(InventoryItemEntity.class)));

        reporter.reportTechnicalFailure(EVENT, PRODUCER, confirmed);

        verify(outbox, never()).append(any());
        verify(idempotency, never()).registerIfAbsent(any(), any(), any());
    }

    @Test
    @DisplayName("TECHNICAL_FAILURE: the same message exhausted twice leaves one answer")
    void technicalFailureAnswersOnce() {
        when(accounts.findOptionalByKey("stu-1", "crs-1")).thenReturn(Optional.empty());
        when(idempotency.registerIfAbsent(answerId, TYPE, PRODUCER)).thenReturn(0);

        reporter.reportTechnicalFailure(EVENT, PRODUCER, confirmed);

        verify(outbox, never()).append(any());
    }
}
