package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseRejected;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifePurchaseRejectionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivePurchaseException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.repositories.messaging.ProcessedEventRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.lives.LifePurchaseConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics.PurchaseResult;
import ar.edu.utn.frc.tup.p4.services.lives.LivesPurchaseService;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.services.messaging.ReplyEventIds;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Evento de consecuencia, con el patron de rechazo de Persona 8 (seccion 10 de
 * persona-8-handoff.md): el intento (registerIfAbsent y credito) va en su propia
 * transaccion. Si la cuenta no existe o esta inactiva, el intento se revierte
 * entero y LIFE_PURCHASE_REJECTED se escribe en una transaccion nueva, sin
 * reintentos. Cualquier otra excepcion es un fallo tecnico y se propaga.
 */
@Slf4j
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.purchase.enabled", havingValue = "true", matchIfMissing = false)
public class LifePurchaseConfirmedHandlerImpl implements LifePurchaseConfirmedHandler {

    /** eventType del rechazo que publica Accounting. */
    static final String REJECTED_EVENT_TYPE = "LIFE_PURCHASE_REJECTED";

    /** Idempotencia comun de Persona 8. */
    private final ProcessedEventRepository processedEventRepository;
    /** Credito de la compra. */
    private final LivesPurchaseService livesPurchaseService;
    /** Lectura del asiento de la orden, para saber si ya se acredito. */
    private final LivesLedgerRepository livesLedgerRepository;
    /** Outbox comun, para el rechazo. */
    private final OutboxEventPort outboxEventPort;
    /** Transacciones del intento y del rechazo. */
    private final PlatformTransactionManager transactionManager;
    /** Serializador del payload del rechazo. */
    private final ObjectMapper objectMapper;
    /** Auditoria comun (S3): escribe la linea despues del commit. */
    private final AuditLogger auditLogger;
    /** Resultado de cada compra, para Prometheus. */
    private final LivesMetrics livesMetrics;
    /** PAR-12 de Cursos: se deja en la cache antes de la transaccion. */
    private final LifeParametersProvider lifeParametersProvider;

    /** {@inheritDoc} */
    @Override
    public void handle(String eventId, String eventType, String sourceService, LifePurchaseConfirmed purchase) {
        if (purchase == null) {
            throw new InvalidLivePurchaseException("Missing purchase payload");
        }
        int quantity = wholeQuantity(purchase.quantity());
        // El tope se pide a Cursos antes de bloquear la cuenta; adentro se lee
        // lo pedido aca (prefetched) y nunca se llama a Cursos.
        try (LifeParametersProvider.Prefetch ignored =
                     lifeParametersProvider.prefetch(purchase.courseCohortId())) {
            credit(eventId, eventType, sourceService, purchase, quantity);
        }
    }

    private void credit(String eventId, String eventType, String sourceService, LifePurchaseConfirmed purchase,
                        int quantity) {
        try {
            // READ COMMITTED, como los demas flujos que bloquean y despues
            // leen: en REPEATABLE READ la guarda de orden duplicada leeria la
            // foto fijada antes del lock.
            TransactionTemplate readCommitted = new TransactionTemplate(transactionManager);
            readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
            readCommitted.executeWithoutResult(status -> {
                if (processedEventRepository.registerIfAbsent(eventId, eventType, sourceService) == 0) {
                    return;
                }
                livesPurchaseService.applyPurchaseCredit(eventId, sourceService, purchase.studentId(),
                        purchase.courseCohortId(), purchase.orderId(), quantity);
            });
        } catch (AccountNotFoundException missing) {
            publishRejection(eventType, sourceService, new LifePurchaseRejected(eventId, purchase.orderId(),
                    purchase.studentId(), purchase.courseCohortId(), quantity,
                    LifePurchaseRejectionReason.ACCOUNT_NOT_FOUND, missing.getMessage()));
        } catch (AccountInactiveException inactive) {
            publishRejection(eventType, sourceService, new LifePurchaseRejected(eventId, purchase.orderId(),
                    purchase.studentId(), purchase.courseCohortId(), quantity,
                    LifePurchaseRejectionReason.ACCOUNT_INACTIVE, inactive.getMessage()));
        }
    }

    // Transaccion nueva, con el intento ya revertido. Si otra entrega
    // ya registro el mensaje, se descarta: no hay segundo rechazo.
    // El rechazo lleva eventId propio; el original va en correlationId.
    private void publishRejection(String eventType, String sourceService, LifePurchaseRejected rejected) {
        TransactionTemplate requiresNew = new TransactionTemplate(transactionManager);
        requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        requiresNew.executeWithoutResult(status -> {
            if (processedEventRepository.registerIfAbsent(rejected.correlationId(), eventType, sourceService) == 0) {
                return;
            }
            writeRejection(UUID.randomUUID().toString(), sourceService, rejected);
        });
    }

    /** {@inheritDoc} */
    @Override
    public void rejectAfterRetries(String eventId, String eventType, String sourceService,
                                   LifePurchaseConfirmed purchase) {
        int quantity = wholeQuantity(purchase.quantity());
        // Transaccion propia: el intento ya esta revertido. El eventId de entrada
        // no se registra, asi el mensaje puede evaluarse de nuevo.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            // Plain read, no lock, on purpose: an account's messages share a
            // partition and uq_lives_ledgers_purchase_order covers the rest.
            // Items do wait for the order lock; do not equalize them.
            if (livesLedgerRepository.existsPurchaseCredit(purchase.orderId())) {
                log.warn("Not answering {} {}: order {} is already credited", eventType, eventId,
                        purchase.orderId());
                return;
            }
            String answerId = ReplyEventIds.of(REJECTED_EVENT_TYPE, eventId);
            if (processedEventRepository.registerIfAbsent(answerId, REJECTED_EVENT_TYPE, sourceService) == 0) {
                return;
            }
            writeRejection(answerId, sourceService, new LifePurchaseRejected(eventId, purchase.orderId(),
                    purchase.studentId(), purchase.courseCohortId(), quantity,
                    LifePurchaseRejectionReason.TECHNICAL_FAILURE,
                    "Technical failure: nothing was credited, send the purchase again"));
        });
    }

    // Debe correr dentro de una transaccion: el outbox y la auditoria se unen a ella.
    private void writeRejection(String outboxEventId, String sourceService, LifePurchaseRejected rejected) {
        outboxEventPort.append(OutboxMessage.builder()
                .eventId(outboxEventId)
                .aggregateType(AggregateTopicResolver.AGGREGATE_LIVES_LEDGER)
                .aggregateId(rejected.orderId())
                .partitionKey(rejected.studentId() + ":" + rejected.courseId())
                .eventType(REJECTED_EVENT_TYPE)
                .payload(serialize(rejected))
                .build());
        // Sin accountId: la cuenta puede no existir.
        // Sale solo si este rechazo se confirma.
        auditLogger.record(AuditEvent.of(REJECTED_EVENT_TYPE, actor(sourceService), AuditResult.REJECTED)
                .reference(rejected.orderId())
                .reason(rejected.reason())
                .detail("eventId", rejected.correlationId())
                .detail("studentId", rejected.studentId())
                .detail("courseId", rejected.courseId())
                .detail("quantity", rejected.quantity())
                .build());
        livesMetrics.purchaseResult(metricResult(rejected.reason()));
    }

    // Sin default: un motivo nuevo no compila hasta tener su resultado en la metrica.
    private static PurchaseResult metricResult(LifePurchaseRejectionReason reason) {
        return switch (reason) {
            case ACCOUNT_NOT_FOUND -> PurchaseResult.ACCOUNT_NOT_FOUND;
            case ACCOUNT_INACTIVE -> PurchaseResult.ACCOUNT_INACTIVE;
            case TECHNICAL_FAILURE -> PurchaseResult.TECHNICAL_FAILURE;
        };
    }

    // La compra la manda Mercado: el actor es el producer del evento.
    private static AuditActor actor(String sourceService) {
        return sourceService == null || sourceService.isBlank()
                ? AuditActor.system() : AuditActor.service(sourceService);
    }

    private String serialize(LifePurchaseRejected rejected) {
        try {
            return objectMapper.writeValueAsString(rejected);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize " + REJECTED_EVENT_TYPE, e);
        }
    }

    private static int wholeQuantity(BigDecimal quantity) {
        if (quantity == null) {
            throw new InvalidLivePurchaseException("The purchased quantity is required");
        }
        try {
            return quantity.intValueExact();
        } catch (ArithmeticException notWhole) {
            throw new InvalidLivePurchaseException("The purchased quantity must be a whole number: " + quantity,
                    notWhole);
        }
    }
}
