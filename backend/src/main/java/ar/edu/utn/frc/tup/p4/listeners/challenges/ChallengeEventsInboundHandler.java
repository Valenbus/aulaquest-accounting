package ar.edu.utn.frc.tup.p4.listeners.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.AttemptStatus;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeType;
import ar.edu.utn.frc.tup.p4.dtos.messaging.InboundEvent;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundEventHandler;
import ar.edu.utn.frc.tup.p4.services.messaging.InboundTopic;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Set;

/**
 * CHALLENGE_COMPLETED/ABORTED/REVERSED de challenges.events hacia la liquidación.
 * Identidad rota (userId, courseId o attemptId): MalformedInboundEventException
 * (DLT). Un campo de un CHALLENGE_COMPLETED mal formado: se rechaza con
 * INVALID_PAYLOAD. challengeId es el id_attempt de Motor, no su challenge_id: el
 * mismo valor que Motor manda como challengeId al reservar (decisión 2026-09-28).
 */
@Component
@ConditionalOnProperty(name = "app.challenges.resolver.enabled", havingValue = "true")
public class ChallengeEventsInboundHandler implements InboundEventHandler {

    /** Intento liquidado por Motor. */
    static final String CHALLENGE_COMPLETED = "CHALLENGE_COMPLETED";

    /** Intento anulado antes de liquidarse. */
    static final String CHALLENGE_ABORTED = "CHALLENGE_ABORTED";

    /** Intento ya liquidado que un profesor revierte a través de Motor. */
    static final String CHALLENGE_REVERSED = "CHALLENGE_REVERSED";

    /** Nota rectificada de un intento ya liquidado; Motor avisa cuántas monedas vale
    * ahora. */
    static final String CHALLENGE_RESULT_RECTIFIED = "CHALLENGE_RESULT_RECTIFIED";

    /** Orquestador de la liquidación; toda la decisión de negocio vive ahí. */
    private final ChallengeResolutionService challengeResolutionService;

    /** PAR-12 de Cursos, pedido antes de la transacción. */
    private final LifeParametersProvider lifeParameters;

    /** Con el flag apagado la rectificación va al DLT (MSG-06): no se pierde. */
    private final boolean rectificationEnabled;

    /**
     * Arma el handler.
     * @param resolutionService orquestador de la liquidación
     * @param parametersProvider PAR-12 de Cursos
     * @param rectificationOn si se atiende CHALLENGE_RESULT_RECTIFIED
     *        (app.challenges.rectification.enabled, prendido por defecto)
     */
    public ChallengeEventsInboundHandler(ChallengeResolutionService resolutionService,
                                         LifeParametersProvider parametersProvider,
                                         @Value("${app.challenges.rectification.enabled:true}")
                                         boolean rectificationOn) {
        this.challengeResolutionService = resolutionService;
        this.lifeParameters = parametersProvider;
        this.rectificationEnabled = rectificationOn;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String topic() {
        return InboundTopic.CHALLENGES_EVENTS.topicName();
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public Set<String> eventTypes() {
        return rectificationEnabled
                ? Set.of(CHALLENGE_COMPLETED, CHALLENGE_ABORTED, CHALLENGE_REVERSED, CHALLENGE_RESULT_RECTIFIED)
                : Set.of(CHALLENGE_COMPLETED, CHALLENGE_ABORTED, CHALLENGE_REVERSED);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public void handle(InboundEvent event) {
        if (CHALLENGE_COMPLETED.equals(event.eventType())) {
            handleCompleted(event);
        } else if (CHALLENGE_REVERSED.equals(event.eventType())) {
            handleReversed(event);
        } else if (CHALLENGE_RESULT_RECTIFIED.equals(event.eventType())) {
            handleRectified(event);
        } else {
            ChallengeClosurePayloadReader.Identity who = ChallengeClosurePayloadReader.readIdentity(event);
            challengeResolutionService.resolveAbortedAttempt(new ChallengeAbortCommand(event.eventId(),
                    event.producer(), who.studentId(), who.courseId(), who.attemptId()));
        }
    }

    /**
     * {@inheritDoc}
     * <p>Todo tipo se responde con TECHNICAL_FAILURE. Una reversión registra
     * el eventId (el profesor la pide de nuevo). Un cierre o una rectificación
     * no, para procesar el reenvío: el cierre con el mismo eventId y la
     * rectificación con otro y la misma revisión.
     */
    @Override
    public void onRetriesExhausted(InboundEvent event, Exception cause) {
        ChallengeClosurePayloadReader.Identity who = ChallengeClosurePayloadReader.readIdentity(event);
        switch (event.eventType()) {
            case CHALLENGE_COMPLETED, CHALLENGE_ABORTED -> challengeResolutionService.rejectClosureTechnicalFailure(
                    technicalFailure(event, who, null));
            case CHALLENGE_RESULT_RECTIFIED -> challengeResolutionService.rejectRectificationTechnicalFailure(
                    technicalFailure(event, who, ChallengeClosurePayloadReader.readRevision(event)));
            case CHALLENGE_REVERSED -> challengeResolutionService.rejectReversal(
                    new ChallengeReversalRejectionCommand(event.eventId(), event.producer(), who.studentId(),
                            who.courseId(), who.attemptId(), ChallengeClosurePayloadReader.TECHNICAL_FAILURE,
                            List.of()));
            default -> {
                // Un tipo que no atendemos no se contesta.
            }
        }
    }

    private static ChallengeTechnicalFailureCommand technicalFailure(InboundEvent event,
            ChallengeClosurePayloadReader.Identity who, Integer resultRevision) {
        return new ChallengeTechnicalFailureCommand(event.eventId(), event.producer(), who.studentId(),
                who.courseId(), who.attemptId(), resultRevision);
    }

    // A field of Motor that is wrong is Motor's error and Motor must hear about
    // it: rejected, not sent to the DLT. Nothing is read from the database here.
    private void handleCompleted(InboundEvent event) {
        ChallengeClosure closure = ChallengeClosurePayloadReader.readCompleted(event);
        ChallengeClosurePayloadReader.Identity who = closure.identity();
        if (closure.isValid()) {
            // Only an approved LIVES credits a life, capped at the cohort maximum:
            // asked to Courses here, before the settlement locks the account.
            boolean creditsALife = closure.challengeType() == ChallengeType.LIVES
                    && closure.verdict() == AttemptStatus.APPROVED;
            try (LifeParametersProvider.Prefetch ignored =
                         creditsALife ? lifeParameters.prefetch(who.courseId()) : null) {
                challengeResolutionService.resolveAttempt(toAttempt(event, closure));
            }
        } else {
            challengeResolutionService.rejectInvalidPayload(new ChallengeInvalidPayloadCommand(event.eventId(),
                    event.producer(), who.studentId(), who.courseId(), who.attemptId(), closure.invalidFields()));
        }
    }

    // The reversal repeats the closure of Motor plus who asked and why. An
    // actor, a reason or a closure field that is wrong is refused with its own
    // reason, before touching the database.
    private void handleReversed(InboundEvent event) {
        ChallengeReversal reversal = ChallengeClosurePayloadReader.readReversal(event);
        ChallengeClosure closure = reversal.closure();
        ChallengeClosurePayloadReader.Identity who = closure.identity();
        if (reversal.rejection() != null) {
            challengeResolutionService.rejectReversal(new ChallengeReversalRejectionCommand(event.eventId(),
                    event.producer(), who.studentId(), who.courseId(), who.attemptId(), reversal.rejection(),
                    fieldsOf(reversal)));
            return;
        }
        // A lost life can come back from a normal challenge, whatever its closure was: a
        // rectification may have made it lost. Asked to Courses here, before the reversal
        // locks the account; a reversal without a life never needs it, and a failed
        // prefetch only matters if a life has to come back.
        boolean mayReturnALife = closure.challengeType() == ChallengeType.NORMAL;
        try (LifeParametersProvider.Prefetch ignored =
                     mayReturnALife ? lifeParameters.prefetch(who.courseId()) : null) {
            challengeResolutionService.reverseSettledAttempt(new ChallengeReversalCommand(toAttempt(event, closure),
                    reversal.reason(), reversal.requestedBy(), reversal.requestedByRole()));
        }
    }

    // A rectification to approved can give a life back (a lost life, or a recovery):
    // the maximum of PAR-12 is asked to Courses here, before the account is locked. A
    // failed prefetch only matters if a life has to be given. A revision, verdict or
    // total that is wrong is refused with INVALID_PAYLOAD, before the database.
    private void handleRectified(InboundEvent event) {
        ChallengeRectification rectification = ChallengeClosurePayloadReader.readRectification(event);
        ChallengeClosurePayloadReader.Identity who = rectification.identity();
        if (rectification.isValid()) {
            boolean mayGiveALife = rectification.status() == AttemptStatus.APPROVED;
            try (LifeParametersProvider.Prefetch ignored =
                         mayGiveALife ? lifeParameters.prefetch(who.courseId()) : null) {
                challengeResolutionService.rectifyResult(new ChallengeRectificationCommand(event.eventId(),
                        event.producer(), who.studentId(), who.courseId(), who.attemptId(),
                        rectification.resultRevision(), rectification.targetCoins(), rectification.status()));
            }
        } else {
            challengeResolutionService.rejectRectification(new ChallengeRectificationRejectionCommand(
                    event.eventId(), event.producer(), who.studentId(), who.courseId(), who.attemptId(),
                    rectification.resultRevision(), rectification.invalidFields()));
        }
    }

    // Invalid fields only explain a REVERSAL_DATA_MISMATCH;
    // with another reason they would mislead.
    private static List<String> fieldsOf(ChallengeReversal reversal) {
        return ChallengeClosurePayloadReader.REVERSAL_DATA_MISMATCH.equals(reversal.rejection())
                ? reversal.closure().invalidFields() : List.of();
    }

    private static ChallengeAttemptCommand toAttempt(InboundEvent event, ChallengeClosure c) {
        ChallengeClosurePayloadReader.Identity who = c.identity();
        return new ChallengeAttemptCommand(event.eventId(), event.producer(), who.studentId(), who.courseId(),
                who.attemptId(), c.challengeType(), c.verdict(), c.coins(), c.subtractLive(), c.itemIds(),
                c.addLive(), c.unreadableFlags(), c.bonusCoins(), c.bonusesUnreadable());
    }
}
