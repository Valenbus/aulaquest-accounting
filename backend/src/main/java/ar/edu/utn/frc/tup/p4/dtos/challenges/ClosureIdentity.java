package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Identity of a closure event of Motor: who sent it and which attempt it is about.
 * Every command that carries it is read the same way when a closure is answered.
 */
public interface ClosureIdentity {

    /** @return eventId of the closure, which goes out as correlationId */
    String eventId();

    /** @return service that sent it */
    String producer();

    /** @return student that owns the attempt */
    String studentId();

    /** @return course of the attempt */
    String courseId();

    /** @return id_attempt of Motor */
    String challengeId();
}
