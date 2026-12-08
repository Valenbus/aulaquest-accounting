package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ClosureIdentity;

/**
 * Identity of a closure of Motor, for liquidations and aborts alike.
 * @param eventId eventId of the closure (goes out as correlationId)
 * @param producer service that sent it
 * @param studentId student that owns the attempt
 * @param courseId course of the attempt
 * @param challengeId id_attempt of Motor
 */
record LiquidationClosure(String eventId, String producer, String studentId, String courseId,
                          String challengeId) {

    /**
     * Builds the closure from any command that carries its identity.
     * @param identity command with the closure data
     * @return the closure of that event
     */
    static LiquidationClosure of(ClosureIdentity identity) {
        return new LiquidationClosure(identity.eventId(), identity.producer(), identity.studentId(),
                identity.courseId(), identity.challengeId());
    }
}
