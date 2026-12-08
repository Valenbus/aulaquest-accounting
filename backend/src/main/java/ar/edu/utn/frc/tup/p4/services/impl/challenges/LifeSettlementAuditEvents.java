package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import java.util.UUID;

/**
 * Arma las lineas de la vida perdida, la recuperada y la no acreditada. Las
 * escribe la liquidacion con record, porque conoce el producer (el actor)
 * y el eventId del evento.
 */
final class LifeSettlementAuditEvents {

    /** El intento desaprobado se llevo la vida reservada (CHALLENGE_DEDUCT). */
    static final String LIFE_DEDUCTED_ACTION = "LIFE_CHALLENGE_DEDUCTED";

    /** El desafio de recuperacion aprobado devolvio una vida. */
    static final String RECOVERY_CREDITED_ACTION = "LIFE_RECOVERY_CREDITED";

    /** El desafio de recuperacion aprobado no acredito: ya estaba en el maximo. */
    static final String RECOVERY_AT_MAXIMUM_ACTION = "LIFE_RECOVERY_AT_MAXIMUM";

    /**
     * El cierre de Motor llego despues de que el job de reservas trabadas libero el
     * hold (#588): se liquida igual, sin reabrir el hold.
     */
    static final String LATE_CLOSURE_ACTION = "LATE_CLOSURE_AFTER_STALE_RELEASE";

    /** Detalle con el eventId del evento de Motor, para unir la linea con el evento. */
    private static final String EVENT_ID = "eventId";

    private LifeSettlementAuditEvents() {
    }

    /**
     * La vida perdida en un intento desaprobado.
     * @param command intento desaprobado
     * @param accountId cuenta ya bloqueada
     * @param hold life hold que el intento acaba de confirmar
     * @return la linea, para record
     */
    static AuditEvent lifeDeducted(ChallengeAttemptCommand command, UUID accountId, LifeHoldEntity hold) {
        return AuditEvent.of(LIFE_DEDUCTED_ACTION, AuditActor.service(command.producer()), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail(EVENT_ID, command.eventId())
                .detail("lifeHoldId", hold.getId())
                .build();
    }

    /**
     * Un cierre que llego despues de que el job de reservas trabadas libero el hold.
     * @param command intento liquidado tarde
     * @param accountId cuenta ya bloqueada
     * @param hold life hold RELEASED con STALE_RESERVATION
     * @return la linea, para record
     */
    static AuditEvent lateClosure(ChallengeAttemptCommand command, UUID accountId, LifeHoldEntity hold) {
        return AuditEvent.of(LATE_CLOSURE_ACTION, AuditActor.service(command.producer()), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail(EVENT_ID, command.eventId())
                .detail("lifeHoldId", hold.getId())
                .detail("challengeType", command.challengeType())
                .detail("verdict", command.verdict())
                .build();
    }

    /**
     * La vida devuelta por un desafio de recuperacion aprobado.
     * @param command intento de recuperacion aprobado
     * @param accountId cuenta ya bloqueada
     * @param entry asiento CHALLENGE_RECOVERY_CREDIT recien escrito
     * @return la linea, para record
     */
    static AuditEvent recoveryCredited(ChallengeAttemptCommand command, UUID accountId,
                                       LivesLedgerEntryEntity entry) {
        return AuditEvent.of(RECOVERY_CREDITED_ACTION, AuditActor.service(command.producer()), AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail(EVENT_ID, command.eventId())
                .detail("entryId", entry.getId())
                .detail("livesAfter", entry.getLivesAfter())
                .build();
    }

    /**
     * La recuperacion aprobada que no acredito: ya estaba en el maximo.
     * @param command intento de recuperacion aprobado
     * @param accountId cuenta ya bloqueada
     * @param currentLives vidas leidas bajo el lock
     * @param maxLives maximo de PAR-12 con el que se decidio
     * @return la linea, para record
     */
    static AuditEvent recoveryAtMaximum(ChallengeAttemptCommand command, UUID accountId, int currentLives,
                                        int maxLives) {
        return AuditEvent.of(RECOVERY_AT_MAXIMUM_ACTION, AuditActor.service(command.producer()),
                        AuditResult.SUCCESS)
                .accountId(accountId)
                .reference(command.challengeId())
                .detail(EVENT_ID, command.eventId())
                .detail("currentLives", currentLives)
                .detail("maxLives", maxLives)
                .build();
    }
}
