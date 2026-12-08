package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

/**
 * Punto de entrada de los cierres de Motor en challenges.events: liquidación de
 * CHALLENGE_COMPLETED, liberación de CHALLENGE_ABORTED, reversión de
 * CHALLENGE_REVERSED y rectificación de CHALLENGE_RESULT_RECTIFIED. Lo invoca
 * {@code ChallengeEventsInboundHandler} desde el despacho común. Cada caso de uso vive en
 * su flujo ({@link ChallengeLiquidationFlow}, {@link ChallengeAbortFlow},
 * {@link ChallengeReversalFlow} y {@link ChallengeRectificationFlow}), que comparten la
 * mecánica de transacciones de {@link ChallengeClosureTransactions}.
 * <p>Si un método retorna normalmente, el mensaje quedó resuelto (liquidado, rechazado
 * por negocio, o descartado por duplicado) y el consumer confirma el offset — este
 * servicio no conoce Kafka. Si propaga una excepción no mapeada, es un fallo técnico: el
 * consumer reintenta (3 intentos) y después lo manda al DLT.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true", matchIfMissing = false)
@SuppressWarnings("PMD.CommentSize")
public class ChallengeResolutionServiceImpl implements ChallengeResolutionService {

    /** Liquidación de CHALLENGE_COMPLETED. */
    private final ChallengeLiquidationFlow liquidation;

    /** Liberación de CHALLENGE_ABORTED. */
    private final ChallengeAbortFlow abort;

    /** Reversión de CHALLENGE_REVERSED. */
    private final ChallengeReversalFlow reversal;

    /** Rectificación de CHALLENGE_RESULT_RECTIFIED. */
    private final ChallengeRectificationFlow rectification;

    /** {@inheritDoc} */
    @Override
    public void resolveAttempt(ChallengeAttemptCommand command) {
        liquidation.resolveAttempt(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rejectInvalidPayload(ChallengeInvalidPayloadCommand command) {
        liquidation.rejectInvalidPayload(command);
    }

    /** {@inheritDoc} */
    @Override
    public void resolveAbortedAttempt(ChallengeAbortCommand command) {
        abort.resolveAbortedAttempt(command);
    }

    /** {@inheritDoc} */
    @Override
    public void reverseSettledAttempt(ChallengeReversalCommand command) {
        reversal.reverseSettledAttempt(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rejectReversal(ChallengeReversalRejectionCommand command) {
        reversal.rejectReversal(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rectifyResult(ChallengeRectificationCommand command) {
        rectification.rectifyResult(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rejectRectification(ChallengeRectificationRejectionCommand command) {
        rectification.rejectRectification(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rejectClosureTechnicalFailure(ChallengeTechnicalFailureCommand command) {
        liquidation.rejectTechnicalFailure(command);
    }

    /** {@inheritDoc} */
    @Override
    public void rejectRectificationTechnicalFailure(ChallengeTechnicalFailureCommand command) {
        rectification.rejectTechnicalFailure(command);
    }
}
