package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;
import ar.edu.utn.frc.tup.p4.exceptions.challenges.ReversalDataMismatchException;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

/**
 * Reversión de un intento ya liquidado a partir de CHALLENGE_REVERSED. Lo invoca
 * {@link ChallengeResolutionServiceImpl}.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeReversalFlow {

    /** Mecánica común de transacciones, idempotencia y bloqueo de la cuenta. */
    private final ChallengeClosureTransactions transactions;

    /** Revierte monedas, vida e ítems de un intento ya liquidado, con la cuenta ya bloqueada. */
    private final ChallengeAttemptReverser reverser;

    /** Cuenta cómo terminó cada cierre de Motor. */
    private final ChallengeLiquidationReporter reporter;

    /**
     * Misma forma que la liquidación: una transacción del intento en READ COMMITTED
     * (idempotencia, bloqueo de la cuenta y {@link ChallengeAttemptReverser}) y, si un motivo
     * de negocio la revierte, {@code LIQUIDATION_REVERSAL_REJECTED} en otra transacción. Las
     * excepciones que {@link LiquidationRejectionReasons#forReversal} traduce las lanzan los
     * colaboradores; cualquier otra es un fallo técnico y se vuelve a lanzar.
     * @param command reversión pedida por Motor
     */
    void reverseSettledAttempt(ChallengeReversalCommand command) {
        transactions.rejectingWithCause(() -> runReversal(command), LiquidationRejectionReasons::forReversal,
                (reason, e) -> publishRejection(LiquidationClosure.of(command.closure()), reason,
                        failedChecks(e)));
    }

    /**
     * No abre la transacción del intento: el rechazo se detectó antes de tocar la base.
     * @param command rechazo detectado al leer el payload
     */
    void rejectReversal(ChallengeReversalRejectionCommand command) {
        publishRejection(LiquidationClosure.of(command), command.reason(), command.invalidFields());
    }

    // Only the name of the check that failed, never a value.
    private static List<String> failedChecks(RuntimeException e) {
        return e instanceof ReversalDataMismatchException mismatch ? List.of(mismatch.getWhat()) : List.of();
    }

    private void runReversal(ChallengeReversalCommand command) {
        ChallengeAttemptCommand closure = command.closure();
        transactions.runOnce(closure.eventId(), ClosureEventType.CHALLENGE_REVERSED, closure.producer(), () -> {
            UUID accountId = transactions.lockAccount(closure.studentId(), closure.courseId());
            reporter.reversed(LiquidationClosure.of(closure), accountId, reverser.reverse(command, accountId));
        });
    }

    private void publishRejection(LiquidationClosure closure, String reason, List<String> invalidFields) {
        transactions.publishInNewTransaction(closure.eventId(), ClosureEventType.CHALLENGE_REVERSED,
                closure.producer(), () -> reporter.reversalRejected(closure, reason, invalidFields));
    }
}
