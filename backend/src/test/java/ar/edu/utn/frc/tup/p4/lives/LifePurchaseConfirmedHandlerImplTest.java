package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.configs.MappersConfig;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.lives.LifePurchaseConfirmedHandlerImpl;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesPurchaseService;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyEventIds;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Fronteras de transaccion de la compra de vidas: que es rechazo de negocio y
 * que es fallo tecnico. El credito en si lo prueba LivesPurchaseIntegrationTest.
 */
class LifePurchaseConfirmedHandlerImplTest {

    private static final String EVENT_ID = "123e4567-e89b-12d3-a456-426614174000";
    private static final String EVENT_TYPE = "LIFE_PURCHASE_CONFIRMED";
    private static final String PRODUCER = "tema-09-market-service";
    private static final LifePurchaseConfirmed PURCHASE =
            new LifePurchaseConfirmed("stu-1", "crs-1", "ord-1", BigDecimal.ONE);

    private final ProcessedEventRepository processedEvents = mock(ProcessedEventRepository.class);
    private final LivesPurchaseService purchaseService = mock(LivesPurchaseService.class);
    private final LivesLedgerRepository ledger = mock(LivesLedgerRepository.class);
    private final OutboxEventPort outbox = mock(OutboxEventPort.class);
    private final PlatformTransactionManager transactionManager = mock(PlatformTransactionManager.class);
    private final LifeParametersProvider lifeParameters = mock(LifeParametersProvider.class);
    private final ObjectMapper mapper = new MappersConfig().objectMapper();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private LifePurchaseConfirmedHandlerImpl handler;

    @BeforeEach
    void setUp() {
        when(transactionManager.getTransaction(any())).thenAnswer(invocation -> new SimpleTransactionStatus());
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1);
        handler = new LifePurchaseConfirmedHandlerImpl(processedEvents, purchaseService, ledger, outbox, transactionManager,
                mapper, new AuditLogger(), new LivesMetrics(registry), lifeParameters);
    }

    private double purchases(String result) {
        Counter counter = registry.find(LivesMetrics.PURCHASE).tag("result", result).counter();
        return counter == null ? 0 : counter.count();
    }

    @Test
    @DisplayName("El servicio recibe el producer del evento, que es el actor de la auditoria")
    void passesTheProducerToThePurchase() {
        handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        verify(purchaseService).applyPurchaseCredit(EVENT_ID, PRODUCER, "stu-1", "crs-1", "ord-1", 1);
    }

    @Test
    @DisplayName("El tope de la cohorte se le pide a Cursos antes de abrir la transaccion de la compra")
    void coursesIsAskedBeforeThePurchaseTransaction() {
        handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(lifeParameters, transactionManager, purchaseService);
        order.verify(lifeParameters).prefetch("crs-1");
        order.verify(transactionManager).getTransaction(any());
        order.verify(purchaseService).applyPurchaseCredit(EVENT_ID, PRODUCER, "stu-1", "crs-1", "ord-1", 1);
    }

    @Test
    @DisplayName("La compra corre en READ COMMITTED: la guarda de orden duplicada lee despues del lock")
    void thePurchaseRunsInReadCommitted() {
        handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        ArgumentCaptor<TransactionDefinition> definition = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager).getTransaction(definition.capture());
        assertEquals(TransactionDefinition.ISOLATION_READ_COMMITTED, definition.getValue().getIsolationLevel());
    }

    @Test
    @DisplayName("Un fallo tecnico se propaga sin publicar rechazo, para que el transporte reintente")
    void technicalFailureIsNotARejection() {
        when(purchaseService.applyPurchaseCredit(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyInt()))
                .thenThrow(new LifeParametersUnavailableException());

        assertThrows(LifeParametersUnavailableException.class,
                () -> handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE));

        verify(transactionManager).rollback(any());
        verify(processedEvents, times(1)).registerIfAbsent(EVENT_ID, EVENT_TYPE, PRODUCER);
        verify(outbox, never()).append(any());
        assertEquals(0, registry.find(LivesMetrics.PURCHASE).counters().stream().mapToDouble(Counter::count).sum(),
                "un reintento no es un resultado");
    }

    @Test
    @DisplayName("Una cuenta inactiva revierte el intento y publica el rechazo en una transaccion nueva")
    void inactiveAccountIsRejectedInANewTransaction() throws Exception {
        when(purchaseService.applyPurchaseCredit(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyInt()))
                .thenThrow(new AccountInactiveException(UUID.randomUUID()));

        List<String> auditLines;
        try (AuditLogCapture audit = AuditLogCapture.start()) {
            handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);
            auditLines = audit.lines("LIFE_PURCHASE_REJECTED");
        }

        assertEquals(1, auditLines.size(), "una linea de auditoria por rechazo");
        assertEquals(1, purchases("account_inactive"), "el rechazo cuenta en la metrica");
        Map<String, String> fields = AuditLogCapture.fields(auditLines.get(0));
        assertAll(
                () -> assertEquals("SERVICE", fields.get("actorType")),
                () -> assertEquals(PRODUCER, fields.get("actor"), "Mercado, no el sistema"),
                () -> assertEquals("-", fields.get("accountId"), "la cuenta puede no existir"),
                () -> assertEquals("ord-1", fields.get("reference")),
                () -> assertEquals("REJECTED", fields.get("result")),
                () -> assertEquals("ACCOUNT_INACTIVE", fields.get("reason")),
                () -> assertEquals(EVENT_ID, fields.get("eventId")),
                () -> assertEquals("stu-1", fields.get("studentId")),
                () -> assertEquals("crs-1", fields.get("courseId")),
                () -> assertEquals("1", fields.get("quantity")));
        ArgumentCaptor<OutboxMessage> sent = ArgumentCaptor.forClass(OutboxMessage.class);
        ArgumentCaptor<TransactionDefinition> transactions = ArgumentCaptor.forClass(TransactionDefinition.class);
        verify(transactionManager, times(2)).getTransaction(transactions.capture());
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRED,
                transactions.getAllValues().get(0).getPropagationBehavior(), "el intento");
        assertEquals(TransactionDefinition.PROPAGATION_REQUIRES_NEW,
                transactions.getAllValues().get(1).getPropagationBehavior(),
                "el rechazo, separado de cualquier transaccion del llamador");
        verify(transactionManager).rollback(any());
        verify(processedEvents, times(2)).registerIfAbsent(EVENT_ID, EVENT_TYPE, PRODUCER);
        verify(outbox).append(sent.capture());
        OutboxMessage message = sent.getValue();
        assertAll(
                () -> assertEquals("LIFE_PURCHASE_REJECTED", message.getEventType()),
                () -> assertEquals("LIVES_LEDGER", message.getAggregateType()),
                () -> assertEquals("ord-1", message.getAggregateId()),
                () -> assertEquals("stu-1:crs-1", message.getPartitionKey()),
                () -> assertNotEquals(EVENT_ID, message.getEventId(), "eventId propio"),
                () -> assertEquals(EVENT_ID, mapper.readTree(message.getPayload()).get("correlation_id").asText()),
                () -> assertEquals("ACCOUNT_INACTIVE", mapper.readTree(message.getPayload()).get("reason").asText()));
    }

    @Test
    @DisplayName("Si otra entrega ya registro el rechazo, no se publica otro")
    void alreadyRegisteredRejectionIsNotPublishedAgain() {
        when(purchaseService.applyPurchaseCredit(anyString(), anyString(), anyString(), anyString(), anyString(),
                anyInt()))
                .thenThrow(new AccountInactiveException(UUID.randomUUID()));
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1, 0);

        try (AuditLogCapture audit = AuditLogCapture.start()) {
            handler.handle(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);
            assertTrue(audit.lines("LIFE_PURCHASE_REJECTED").isEmpty(), "sin segunda linea de auditoria");
        }

        verify(outbox, never()).append(any());
        assertEquals(0, purchases("account_inactive"), "el rechazo ya contado no suma otra vez");
    }

    private static String answerId() {
        return ReplyEventIds.of("LIFE_PURCHASE_REJECTED", EVENT_ID);
    }

    @Test
    @DisplayName("Al agotar los reintentos contesta TECHNICAL_FAILURE y no registra el eventId de entrada")
    void exhaustedRetriesAnswerTechnicalFailure() throws Exception {
        when(ledger.existsPurchaseCredit("ord-1")).thenReturn(false);

        handler.rejectAfterRetries(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        ArgumentCaptor<OutboxMessage> sent = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(sent.capture());
        verify(processedEvents).registerIfAbsent(answerId(), "LIFE_PURCHASE_REJECTED", PRODUCER);
        verify(processedEvents, never()).registerIfAbsent(EVENT_ID, EVENT_TYPE, PRODUCER);
        OutboxMessage message = sent.getValue();
        assertAll(
                () -> assertEquals(answerId(), message.getEventId(), "eventId derivado del de entrada"),
                () -> assertEquals("LIFE_PURCHASE_REJECTED", message.getEventType()),
                () -> assertEquals(EVENT_ID, mapper.readTree(message.getPayload()).get("correlation_id").asText()),
                () -> assertEquals("TECHNICAL_FAILURE", mapper.readTree(message.getPayload()).get("reason").asText()),
                () -> assertEquals(1, purchases("technical_failure")));
    }

    @Test
    @DisplayName("Con la orden ya acreditada no contesta nada")
    void exhaustedRetriesWithACreditedOrderAreNotAnswered() {
        when(ledger.existsPurchaseCredit("ord-1")).thenReturn(true);

        handler.rejectAfterRetries(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        verify(outbox, never()).append(any());
        verify(processedEvents, never()).registerIfAbsent(anyString(), anyString(), anyString());
        assertEquals(0, purchases("technical_failure"));
    }

    @Test
    @DisplayName("El mismo mensaje agotado dos veces deja un solo aviso")
    void exhaustedTwiceAnswersOnce() {
        when(ledger.existsPurchaseCredit("ord-1")).thenReturn(false);
        when(processedEvents.registerIfAbsent(anyString(), anyString(), anyString())).thenReturn(1, 0);

        handler.rejectAfterRetries(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);
        handler.rejectAfterRetries(EVENT_ID, EVENT_TYPE, PRODUCER, PURCHASE);

        verify(outbox, times(1)).append(any());
    }
}
