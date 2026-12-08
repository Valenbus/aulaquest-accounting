package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Rectificación de la nota de un intento a partir de CHALLENGE_RESULT_RECTIFIED. Lo
 * invoca {@link ChallengeResolutionServiceImpl}.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeRectificationFlow {

    /** Mecánica común de transacciones, idempotencia y bloqueo de la cuenta. */
    private final ChallengeClosureTransactions transactions;

    /** Ajusta monedas, vida, escudo y cargas de un intento rectificado. */
    private final ChallengeResultRectifier rectifier;

    /** Cuenta cómo terminó cada cierre de Motor. */
    private final ChallengeLiquidationReporter reporter;

    /**
     * Misma forma que la reversión: la transacción del intento en READ COMMITTED y, si un
     * motivo de negocio la revierte, {@code LIQUIDATION_ADJUSTMENT_REJECTED} en otra
     * transacción. Las excepciones que {@link LiquidationRejectionReasons#forAdjustment}
     * traduce las lanzan los colaboradores; cualquier otra es un fallo técnico y se
     * vuelve a lanzar.
     * @param command rectificación pedida por Motor
     */
    void rectifyResult(ChallengeRectificationCommand command) {
        transactions.rejectingBusinessFailures(() -> runRectification(command),
                LiquidationRejectionReasons::forAdjustment,
                reason -> publishRejection(LiquidationClosure.of(command), command.resultRevision(), reason,
                        List.of()));
    }

    /**
     * No abre la transacción del intento: el rechazo se detectó antes de tocar la base.
     * @param command rechazo detectado al leer el payload
     */
    void rejectRectification(ChallengeRectificationRejectionCommand command) {
        publishRejection(LiquidationClosure.of(command), command.resultRevision(),
                ChallengeClosureTransactions.INVALID_PAYLOAD_REASON, command.invalidFields());
    }

    /**
     * Responde {@code LIQUIDATION_ADJUSTMENT_REJECTED} con {@code TECHNICAL_FAILURE} a una
     * rectificación que agotó los reintentos. No registra el {@code eventId}, como el resto de
     * las fallas técnicas.
     * @param command identidad del intento y revisión, si se pudo leer
     */
    void rejectTechnicalFailure(ChallengeTechnicalFailureCommand command) {
        LiquidationClosure closure = LiquidationClosure.of(command);
        transactions.publishWithoutRegistering(() -> reporter.adjustmentRejected(closure,
                command.resultRevision(), ChallengeClosureTransactions.TECHNICAL_FAILURE_REASON, List.of()));
    }

    private void runRectification(ChallengeRectificationCommand command) {
        transactions.runOnce(command.eventId(), ClosureEventType.CHALLENGE_RESULT_RECTIFIED, command.producer(),
                () -> {
                    UUID accountId = transactions.lockAccount(command.studentId(), command.courseId());
                    AdjustmentOutcome outcome = rectifier.rectify(command, accountId);
                    reporter.adjusted(LiquidationClosure.of(command), accountId, command.resultRevision(), outcome);
                });
    }

    private void publishRejection(LiquidationClosure closure, Integer resultRevision, String reason,
                                  List<String> invalidFields) {
        transactions.publishInNewTransaction(closure.eventId(), ClosureEventType.CHALLENGE_RESULT_RECTIFIED,
                closure.producer(),
                () -> reporter.adjustmentRejected(closure, resultRevision, reason, invalidFields));
    }
}
