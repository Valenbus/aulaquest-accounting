package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.entity.challenges.ChallengeClosureType;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeLifeOutcomeService;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeSettlementService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Liquidación de un intento a partir de CHALLENGE_COMPLETED. Lo invoca
 * {@link ChallengeResolutionServiceImpl}; la forma de las dos transacciones
 * (la del intento y la del rechazo) está en {@link ChallengeClosureTransactions}.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeLiquidationFlow {

    /** Mecánica común de transacciones, idempotencia y bloqueo de la cuenta. */
    private final ChallengeClosureTransactions transactions;

    /** Registro de cierres (challenge_settlements): rechaza un segundo cierre del mismo intento. */
    private final ChallengeSettlementService settlementService;

    /** Liquidación de monedas, vida e ítems de un intento, con la cuenta ya bloqueada. */
    private final ChallengeAttemptSettler settler;

    /** Cuenta cómo terminó cada cierre de Motor: LIQUIDATION_APPLIED o LIQUIDATION_REJECTED. */
    private final ChallengeLiquidationReporter reporter;

    /** Fuente autoritativa por intento del efecto efectivo de vidas. */
    private final ChallengeLifeOutcomeService lifeOutcomeService;

    /**
     * Liquida el intento. No lleva {@code @Transactional}: si el {@code try/catch} estuviera
     * <i>adentro</i> del método que intercepta el proxy, Spring nunca vería el error y la
     * transacción intentaría <b>comitear</b>. Por eso arma sus dos transacciones a mano: la
     * del intento ({@link #runAttempt}) y, si hace falta, la del rechazo
     * ({@link #publishRejection}, con {@code PROPAGATION_REQUIRES_NEW}).
     * <p>El {@code try/catch} de {@link ChallengeClosureTransactions#rejectingWithCause} es el
     * único lugar que atrapa excepciones de negocio. Las que
     * {@link LiquidationRejectionReasons#forLiquidation} sabe traducir las <b>lanzan los
     * colaboradores</b> (ver el {@code @throws} de cada una):
     * <ul>
     *   <li>{@code AttemptAlreadySettledException} y {@code AttemptAlreadyAbortedException} →
     *       {@code settlementService}, en {@link #requireNotAlreadySettled}, apenas se bloquea la
     *       cuenta y antes de cualquier otro colaborador: el intento ya tiene un cierre registrado en
     *       esa cuenta (challenge_settlements), liquidado o anulado. Vale para todos los tipos de
     *       desafío, con o sin hold.</li>
     *   <li>{@code LifeHoldInvalidStateException} → {@code lifeHoldTransactionService}, en
     *       {@code resolveLifeHold}, cuando el hold ya no está PENDING. Queda como defensa de
     *       respaldo: un hold cerrado tiene su cierre registrado, salvo en los intentos cerrados
     *       antes de que existiera la tabla (sin backfill). {@code LifeHoldNotFoundException}
     *       ya no sale de la liquidación: sin hold (intento con {@code lifeAtStake = false}) se
     *       liquida sin vida; el mapeo queda por si el hold desapareciera entre la lectura y la
     *       resolución, algo que el lock de la cuenta impide.</li>
     *   <li>{@code AccountNotFoundException} → {@code accountAccessService}, en
     *       {@code lockByKey} (dentro de {@link ChallengeClosureTransactions#lockAccount}). Es la
     *       única fuente posible, porque los demás colaboradores ya reciben {@code accountId}
     *       resuelto.</li>
     *   <li>{@code AccountInactiveException} → {@link ChallengeClosureTransactions#lockAccount},
     *       que valida la cuenta activa apenas la bloquea, antes de llamar a ningún colaborador.
     *       Es la fuente de todas las ramas, incluida la recuperación desaprobada y la anulación,
     *       que no tienen otro colaborador que lo valide ({@code resolveReservedItemsForChallenge}
     *       tampoco lo hace). Los colaboradores ({@code coinsCreditService},
     *       {@code lifeHoldTransactionService}, {@code lifeCreditService}) lo vuelven a
     *       validar, pero ya no se llega a ellos con la cuenta inactiva.</li>
     *   <li>{@code InvalidChallengeCreditAmountException} → {@code coinsCreditService},
     *       en {@code applyChallengeCredit}, solo en la rama aprobada.</li>
     *   <li>{@code ChallengeCreditAlreadyAppliedException} → {@code coinsCreditService},
     *       en {@code applyChallengeCredit}: el intento ya acreditó en esa cuenta. Segunda
     *       defensa detrás del registro de cierres; sale antes de resolver el hold, así que
     *       gana a {@code LIFE_HOLD_INVALID_STATE}.</li>
     * </ul>
     * Cualquier otra excepción no está en esa lista: {@link LiquidationRejectionReasons#forLiquidation}
     * devuelve {@code null} y se vuelve a lanzar tal cual, sin publicar {@code LIQUIDATION_REJECTED}.
     * @param command cierre de Motor a liquidar
     */
    void resolveAttempt(ChallengeAttemptCommand command) {
        transactions.rejectingBusinessFailures(() -> runAttempt(command), LiquidationRejectionReasons::forLiquidation,
                reason -> publishRejection(LiquidationClosure.of(command), reason, List.of()));
    }

    /**
     * No abre la transacción del intento: el payload se rechazó antes de tocar la base,
     * así que no hay nada que revertir. Va directo a {@link #publishRejection}, que registra
     * la idempotencia y escribe el rechazo en una transacción propia.
     * @param command cierre con campos de Motor inválidos
     */
    void rejectInvalidPayload(ChallengeInvalidPayloadCommand command) {
        publishRejection(LiquidationClosure.of(command), ChallengeClosureTransactions.INVALID_PAYLOAD_REASON,
                command.invalidFields());
    }

    /**
     * Responde {@code LIQUIDATION_REJECTED} con {@code TECHNICAL_FAILURE} a un cierre (liquidado
     * o anulado) que agotó los reintentos. No registra el {@code eventId}: Motor reenvía el
     * cierre con el mismo id y tiene que procesarse como uno nuevo.
     * @param command identidad del cierre
     */
    void rejectTechnicalFailure(ChallengeTechnicalFailureCommand command) {
        LiquidationClosure closure = LiquidationClosure.of(command);
        transactions.publishWithoutRegistering(() -> reporter.rejected(closure,
                ChallengeClosureTransactions.TECHNICAL_FAILURE_REASON, List.of()));
    }

    /**
     * Transacción del intento (idempotencia + liquidación), {@code PROPAGATION_REQUIRED}
     * — la crea si no hay una activa, cosa que hoy siempre pasa porque el handler no
     * abre ninguna. Si algo de acá adentro tira, esta transacción se revierte completa
     * (incluido el {@code registerIfAbsent}) antes de que la excepción llegue al
     * {@code catch} de {@link #resolveAttempt}. Bloquea la cuenta, registra el cierre y
     * rechaza un segundo cierre del intento ({@link #requireNotAlreadySettled}, para todos los
     * tipos), delega la liquidación en {@link ChallengeAttemptSettler} y al final, después de
     * los colaboradores, escribe LIQUIDATION_APPLIED: si algo falla antes, no sale nada, y
     * tampoco queda la fila del cierre.
     * <p>Corre en {@code READ COMMITTED}, ver {@link ChallengeClosureTransactions}.
     * @param command datos del intento liquidado
     */
    private void runAttempt(ChallengeAttemptCommand command) {
        transactions.runOnce(command.eventId(), ClosureEventType.CHALLENGE_COMPLETED, command.producer(), () -> {
            UUID accountId = transactions.lockAccount(command.studentId(), command.courseId());
            requireNotAlreadySettled(accountId, command);
            SettledAttemptOutcome settled = settler.settleWithOutcome(command, accountId);
            ChallengeLifeOutcomeSnapshot snapshot = lifeOutcomeService.recordSettledOutcome(
                    accountId,
                    command.challengeId(),
                    ChallengeClosureType.COMPLETED,
                    settled.lifeDelta(),
                    settled.lifeReason(),
                    command.eventId());
            reporter.applied(LiquidationClosure.of(command), accountId, settled.result(), snapshot);
        });
    }

    /**
     * Registra el CHALLENGE_COMPLETED en challenge_settlements, apenas se bloquea la cuenta y
     * para todos los tipos. Un segundo cierre del intento, con otro {@code eventId}, se rechaza
     * según cómo terminó el primero. La fila va en la transacción del intento: si se rechaza o
     * falla, no queda.
     * @param accountId cuenta ya bloqueada
     * @param command cierre que se registra
     */
    private void requireNotAlreadySettled(UUID accountId, ChallengeAttemptCommand command) {
        settlementService.registerCompleted(accountId, command.challengeId(), command.challengeType(),
                command.verdict(), command.eventId());
    }

    // Otra transacción, porque la del intento ya se revirtió; correlationId es el eventId original.
    private void publishRejection(LiquidationClosure closure, String reason, List<String> invalidFields) {
        transactions.publishInNewTransaction(closure.eventId(), ClosureEventType.CHALLENGE_COMPLETED,
                closure.producer(), () -> reporter.rejected(closure, reason, invalidFields));
    }
}
