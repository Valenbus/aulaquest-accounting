package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivePurchaseException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics.PurchaseResult;
import ar.edu.utn.frc.tup.p4.services.lives.LivesPurchaseService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import java.util.Optional;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Compra de vidas: bloquea la cuenta, trunca el credito al maximo de PAR-12 y
 * asienta el delta real con su LIFE_CREDITED. No toca monedas, holds,
 * reservedLives ni totalLivesLost.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.purchase.enabled", havingValue = "true", matchIfMissing = false)
public class LivesPurchaseServiceImpl implements LivesPurchaseService {

    /** Motivo de auditoria de una orden que ya habia acreditado vidas. */
    static final String ORDER_ALREADY_CREDITED = "ORDER_ALREADY_CREDITED";

    /** Acceso y bloqueo de cuentas de Persona 1. */
    private final AccountAccessService accountAccessService;
    /** Instantanea de PAR-12 de Persona 1. */
    private final LifeParametersProvider lifeParametersProvider;
    /** Escritor del asiento y su evento. */
    private final LivesLedgerWriteService livesLedgerWriteService;
    /** Ledger de vidas, para la guarda por orden. */
    private final LivesLedgerRepository livesLedgerRepository;
    /** Auditoria comun (S3): escribe la linea despues del commit. */
    private final AuditLogger auditLogger;
    /** Resultado de cada compra, para Prometheus. */
    private final LivesMetrics livesMetrics;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<LivesLedgerEntryEntity> applyPurchaseCredit(String eventId, String sourceService,
                                                                String studentId, String courseId,
                                                                String orderId, int quantity) {
        if (quantity <= 0) {
            throw new InvalidLivePurchaseException("The purchased quantity must be positive");
        }
        if (isBlank(orderId) || isBlank(studentId) || isBlank(courseId)) {
            throw new InvalidLivePurchaseException("studentId, courseId and orderId are required");
        }
        StudentAccount account = accountAccessService.lockByKey(new AccountKey(studentId, courseId));
        // La misma orden con otro eventId ya acredito: no hay otro asiento.
        // Antes de requireActive: no se rechaza por una baja posterior.
        if (livesLedgerRepository.existsPurchaseCredit(orderId)) {
            auditLogger.record(AuditEvent.of("LIFE_PURCHASE_DUPLICATE_ORDER", actor(sourceService),
                            AuditResult.DUPLICATE)
                    .accountId(account.getAccountId())
                    .reference(orderId)
                    .reason(ORDER_ALREADY_CREDITED)
                    .detail("eventId", eventId)
                    .detail("purchased", quantity)
                    .build());
            livesMetrics.purchaseResult(PurchaseResult.DUPLICATE_ORDER);
            return Optional.empty();
        }
        account.requireActive();
        // Con la cuenta bloqueada nunca se llama a Cursos: lo pidio antes el handler.
        LifeParameters parameters = lifeParametersProvider.prefetched(account.getKey().courseCohortId());
        int currentLives = account.getCurrentLives();
        // Sobre el maximo es valido (se bajo el tope de la cohorte): acredita 0.
        int appliedDelta = account.creditLives(quantity, parameters.maxLives());
        int livesAfter = currentLives + appliedDelta;
        accountAccessService.saveLocked(account);
        LivesLedgerEntryEntity entry = livesLedgerWriteService.recordCreditEntry(account.getAccountId(),
                appliedDelta, livesAfter, LifeMovementType.LIFE_PURCHASE_CREDIT, orderId,
                SystemActor.systemUserId());
        // Lo pedido y lo acreditado: applied puede ser 0.
        auditLogger.record(AuditEvent.of("LIFE_PURCHASE_CREDITED", actor(sourceService), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(orderId)
                .detail("entryId", entry.getId())
                .detail("eventId", eventId)
                .detail("purchased", quantity)
                .detail("applied", appliedDelta)
                .detail("livesAfter", livesAfter)
                .detail("maxLives", parameters.maxLives())
                .build());
        livesMetrics.purchaseCredited(quantity, appliedDelta);
        return Optional.of(entry);
    }

    // La compra la manda Mercado: el actor es el producer del evento.
    private static AuditActor actor(String sourceService) {
        return isBlank(sourceService) ? AuditActor.system() : AuditActor.service(sourceService);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
