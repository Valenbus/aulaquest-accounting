package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeReason;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeLiquidationMetrics.Result;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Liberación de un intento abierto a partir de CHALLENGE_ABORTED. Lo invoca
 * {@link ChallengeResolutionServiceImpl}.
 */
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeAbortFlow {

    /** Mecánica común de transacciones, idempotencia y bloqueo de la cuenta. */
    private final ChallengeClosureTransactions transactions;

    /** Registro de cierres (challenge_settlements): rechaza un segundo cierre del mismo intento. */
    private final ChallengeSettlementService settlementService;

    /** Resolución de holds de vida; también su lectura sin lock antes de anular. */
    private final LifeHoldTransactionService lifeHoldTransactionService;

    /** Resolución de ítems reservados. */
    private final InventoryItemService inventoryItemService;

    /** Cuenta cómo terminó cada cierre de Motor: LIQUIDATION_APPLIED o LIQUIDATION_REJECTED. */
    private final ChallengeLiquidationReporter reporter;

    /** Fuente autoritativa por intento del efecto efectivo de vidas. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;

    /**
     * Contrato confirmado con Motor (G09, 2026-09-27): un {@code CHALLENGE_ABORTED}
     * nunca movió recursos (el intento nunca llegó a liquidarse), así que esta rama
     * nunca toca coins_ledgers ni lives_ledgers. Con el life_hold PENDING, delega en
     * {@code releaseForChallengeCancellation}, que lo libera con motivo
     * {@code CHALLENGE_ABORTED}, devuelve los ítems RESERVED y publica
     * LIFE_HOLD_RELEASED. Sin hold PENDING (desafío LIVES o intento iniciado con
     * {@code lifeAtStake = false}) solo devuelve los ítems RESERVED de ese intento.
     * <p>Antes de leer el hold registra la anulación en challenge_settlements
     * ({@link #requireNotAlreadySettled}): una anulación de un intento que ya tiene un
     * cierre en esa cuenta, con otro {@code eventId}, se rechaza con
     * {@code ATTEMPT_ALREADY_SETTLED} (ya se liquidó) o {@code ATTEMPT_ALREADY_ABORTED}
     * (ya se anuló). Un hold ya liberado sin cierre registrado solo queda en los intentos
     * cerrados antes de que existiera la tabla: ahí sigue siendo un no-op.
     * <p>El hold se lee antes de liberar, no se atrapa la excepción después: una
     * excepción que cruza el servicio de life holds (MANDATORY) deja la transacción
     * marcada rollback-only aunque se atrape.
     * <p>Cuenta inexistente o inactiva (decisión 2026-10-02): se trata igual que la
     * liquidación. La transacción de {@link #runAbort} se revierte entera y se publica
     * {@code LIQUIDATION_REJECTED} ({@code ACCOUNT_NOT_FOUND} o {@code ACCOUNT_INACTIVE})
     * en una transacción nueva, sin reintentos ni DLT. Igual con un cierre repetido.
     * Cualquier otra excepción {@link LiquidationRejectionReasons#forAbort} la deja pasar
     * como fallo técnico.
     * @param command anulación de Motor a procesar
     */
    void resolveAbortedAttempt(ChallengeAbortCommand command) {
        transactions.rejectingBusinessFailures(() -> runAbort(command), LiquidationRejectionReasons::forAbort,
                reason -> publishRejection(LiquidationClosure.of(command), reason));
    }

    /**
     * Transacción de la anulación (idempotencia + registro del cierre + liberación), con
     * la misma forma que la de la liquidación: si algo adentro tira, se revierte completa,
     * incluidos el {@code registerIfAbsent} y la fila del cierre, antes de llegar al
     * {@code catch} de {@link #resolveAbortedAttempt}.
     * <p>Corre en {@code READ COMMITTED}, ver {@link ChallengeClosureTransactions}.
     * @param command anulación a procesar
     */
    private void runAbort(ChallengeAbortCommand command) {
        transactions.runOnce(command.eventId(), ClosureEventType.CHALLENGE_ABORTED, command.producer(), () -> {
            UUID accountId = transactions.lockAccount(command.studentId(), command.courseId());
            requireNotAlreadySettled(accountId, command);
            boolean pendingHold = lifeHoldTransactionService.findLifeHold(accountId, command.challengeId())
                    .filter(LifeHoldEntity::isPending)
                    .isPresent();
            if (pendingHold) {
                lifeHoldTransactionService.releaseForChallengeCancellation(accountId, command.challengeId());
            } else {
                log.info("CHALLENGE_ABORTED {} sin life_hold PENDING para la cuenta {} y el desafío {}: solo se "
                        + "liberan los ítems RESERVED", command.eventId(), accountId, command.challengeId());
                inventoryItemService.releaseReservedItemsForChallenge(accountId, command.challengeId());
            }
            ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.recordSettledOutcome(
                    accountId,
                    command.challengeId(),
                    ChallengeClosureType.ABORTED,
                    0,
                    ChallengeLifeOutcomeReason.CHALLENGE_ABORTED,
                    command.eventId());
            reporter.applied(LiquidationClosure.of(command), accountId, Result.ABORTED, snapshot);
        });
    }

    /**
     * Registra el CHALLENGE_ABORTED en challenge_settlements, con las mismas reglas que la
     * liquidación: si el intento ya tiene un cierre en esa cuenta, se rechaza según cómo
     * terminó el primero.
     * @param accountId cuenta ya bloqueada
     * @param command anulación que se registra
     */
    private void requireNotAlreadySettled(UUID accountId, ChallengeAbortCommand command) {
        settlementService.registerAborted(accountId, command.challengeId(), command.eventId());
    }

    // Otra transacción, porque la del intento ya se revirtió; correlationId es el eventId original.
    private void publishRejection(LiquidationClosure closure, String reason) {
        transactions.publishInNewTransaction(closure.eventId(), ClosureEventType.CHALLENGE_ABORTED,
                closure.producer(), () -> reporter.rejected(closure, reason, List.of()));
    }
}
