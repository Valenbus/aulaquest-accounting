package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeCreditedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeDebitedPayload;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeLedgerEventType;
import ar.edu.utn.frc.tup.p4.dtos.lives.LifeMovementReversedPayload;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lives.InvalidLivesLedgerEntryException;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesMetrics;
import ar.edu.utn.frc.tup.p4.services.messaging.AggregateTopicResolver;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxEventPort;
import ar.edu.utn.frc.tup.p4.services.messaging.OutboxMessage;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Escritor append-only del ledger de vidas, espejo del de monedas: asiento y
 * evento en el outbox dentro de la transaccion del llamador (MANDATORY). No
 * modifica contadores ni toma locks. recordCreditEntry acepta los tres creditos
 * del modelo, incluido INITIAL_CREDIT (lo usa InitialLivesAdapter).
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.writer.enabled", havingValue = "true", matchIfMissing = false)
public class LivesLedgerWriteServiceImpl implements LivesLedgerWriteService {

    /** Separador de la partition key studentId:courseId. */
    private static final String PARTITION_SEPARATOR = ":";

    /** Delta fijo de un credito por recuperacion. */
    private static final int RECOVERY_DELTA = 1;

    /** Ledger append-only; exige una transaccion de escritura activa. */
    private final LivesLedgerRepository ledgerRepository;
    /** accounting.lives.movements: un asiento confirmado por tipo. */
    private final LivesMetrics livesMetrics;
    /** Acceso a cuentas de Persona 1, solo para la identidad del evento. */
    private final AccountAccessService accountAccessService;
    /** Outbox comun de Persona 8, escrito en la misma transaccion. */
    private final OutboxEventPort outboxEventPort;
    /** Serializador del payload del evento. */
    private final ObjectMapper objectMapper;

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordCreditEntry(UUID accountId, int appliedDelta, int livesAfter,
                                                    LifeMovementType movementType, String sourceReferenceId,
                                                    String createdUser) {
        return recordEntry(creditEntry(accountId, appliedDelta, livesAfter, movementType, sourceReferenceId,
                createdUser));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordChallengeDeduct(UUID accountId, int livesAfter, String challengeId,
                                                        String createdUser) {
        // challengeId es el attempt id de Motor. La linea LIFE_CHALLENGE_DEDUCTED la
        // escribe ChallengeAttemptSettler, que conoce el producer y el eventId del evento.
        return recordEntry(LivesLedgerEntryEntity.challengeDeduct(accountId, livesAfter, challengeId, null,
                createdUser));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordLateChallengeDeduct(UUID accountId, int quantity, int livesAfter,
                                                            String challengeId, String createdUser) {
        return recordEntry(LivesLedgerEntryEntity.lateChallengeDeduct(accountId, quantity, livesAfter, challengeId,
                createdUser));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordReversal(LivesLedgerEntryEntity original, int quantity, int livesAfter,
                                                 UUID actorId, ActorRole actorRole, String reason) {
        return recordEntry(LivesLedgerEntryEntity.reversal(original, quantity, livesAfter, actorId, actorRole,
                reason));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordAdjustment(LifeMovementType movementType, UUID accountId, int quantity,
                                                   int livesAfter, String challengeId, int resultRevision) {
        String user = SystemActor.SYSTEM_USER_ID;
        LivesLedgerEntryEntity entry = switch (movementType) {
            case CHALLENGE_LOSS_ADJUSTMENT_DEBIT ->
                    LivesLedgerEntryEntity.lossAdjustmentDebit(accountId, quantity, livesAfter, challengeId, user,
                            resultRevision);
            case CHALLENGE_LOSS_ADJUSTMENT_CREDIT ->
                    LivesLedgerEntryEntity.lossAdjustmentCredit(accountId, quantity, livesAfter, challengeId, user,
                            resultRevision);
            case CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT ->
                    LivesLedgerEntryEntity.recoveryAdjustmentDebit(accountId, livesAfter, challengeId, user,
                            resultRevision);
            case CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT ->
                    LivesLedgerEntryEntity.recoveryAdjustmentCredit(accountId, quantity, livesAfter, challengeId,
                            user, resultRevision);
            default -> throw new InvalidLivesLedgerEntryException("Not an adjustment movement: " + movementType);
        };
        return recordEntry(entry);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public LivesLedgerEntryEntity recordReversalWithoutOriginal(UUID accountId, int livesAfter, String challengeId,
                                                                UUID actorId, ActorRole actorRole, String reason) {
        return recordEntry(LivesLedgerEntryEntity.reversalWithoutOriginal(accountId, livesAfter, challengeId,
                actorId, actorRole, reason));
    }

    /**
     * Unico camino de escritura: inserta el asiento y escribe su evento en el outbox.
     * @param entry asiento ya validado por su fabrica
     * @return el asiento persistido
     */
    private LivesLedgerEntryEntity recordEntry(LivesLedgerEntryEntity entry) {
        ledgerRepository.insert(entry);
        publishEntryEvent(entry);
        // Despues del commit: un asiento revertido no suma.
        livesMetrics.movement(entry.getMovementType());
        return entry;
    }

    private static LivesLedgerEntryEntity creditEntry(UUID accountId, int appliedDelta, int livesAfter,
                                                      LifeMovementType movementType, String sourceReferenceId,
                                                      String createdUser) {
        if (movementType == null) {
            throw new InvalidLivesLedgerEntryException("A credit movement type is required");
        }
        return switch (movementType) {
            case INITIAL_CREDIT -> {
                if (appliedDelta != livesAfter) {
                    throw new InvalidLivesLedgerEntryException(
                            "An initial credit starts from zero: the delta must equal lives after");
                }
                yield LivesLedgerEntryEntity.initialCredit(accountId, appliedDelta, sourceReferenceId, createdUser);
            }
            case CHALLENGE_RECOVERY_CREDIT -> {
                if (appliedDelta != RECOVERY_DELTA) {
                    throw new InvalidLivesLedgerEntryException("A recovery credit always awards exactly one life");
                }
                yield LivesLedgerEntryEntity.recoveryCredit(accountId, livesAfter, sourceReferenceId, createdUser);
            }
            case LIFE_PURCHASE_CREDIT -> LivesLedgerEntryEntity.purchaseCredit(accountId, appliedDelta, livesAfter,
                    sourceReferenceId, createdUser);
            case CHALLENGE_DEDUCT, LIFE_REVERSAL, CHALLENGE_LOSS_ADJUSTMENT_DEBIT,
                    CHALLENGE_LOSS_ADJUSTMENT_CREDIT, CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT,
                    CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT -> throw new InvalidLivesLedgerEntryException(
                    "Not a credit movement: " + movementType);
        };
    }

    private void publishEntryEvent(LivesLedgerEntryEntity entry) {
        LifeLedgerEventType eventType = LifeLedgerEventType.resolveFrom(entry.getMovementType());
        StudentAccount account = accountAccessService.findById(entry.getAccountId());
        AccountKey key = account.getKey();
        // El llamador ya actualizo totalLivesLost en esta transaccion: findById lo ve.
        boolean neverLostALife = account.getTotalLivesLost() == 0;
        // Contrato: LIFE_DEBITED manda la cantidad sin signo; una reversion, con signo.
        Object payload = switch (eventType) {
            case LIFE_CREDITED -> new LifeCreditedPayload(key.studentId(), key.courseCohortId(), entry.getQuantity(),
                    entry.getLivesAfter(), entry.getMovementType(), entry.getSourceReferenceId(), neverLostALife);
            case LIFE_DEBITED -> new LifeDebitedPayload(key.studentId(), key.courseCohortId(),
                    Math.abs(entry.getQuantity()), entry.getLivesAfter(), entry.getMovementType(),
                    entry.getSourceReferenceId(), neverLostALife);
            case LIFE_MOVEMENT_REVERSED -> new LifeMovementReversedPayload(key.studentId(), key.courseCohortId(),
                    entry.getQuantity(), entry.getLivesAfter(), entry.getMovementType(),
                    entry.getSourceReferenceId(), neverLostALife, entry.getReversionOfId());
        };
        outboxEventPort.append(OutboxMessage.builder()
                .eventId(UUID.randomUUID().toString())
                .aggregateType(AggregateTopicResolver.AGGREGATE_LIVES_LEDGER)
                .aggregateId(entry.getAccountId().toString())
                .partitionKey(key.studentId() + PARTITION_SEPARATOR + key.courseCohortId())
                .eventType(eventType.name())
                .payload(serialize(payload))
                .build());
    }

    private String serialize(Object payload) {
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize lives accounting event", e);
        }
    }
}
