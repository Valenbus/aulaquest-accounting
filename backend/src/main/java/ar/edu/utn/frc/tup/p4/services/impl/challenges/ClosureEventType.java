package ar.edu.utn.frc.tup.p4.services.impl.challenges;

/** eventType con el que se registra la idempotencia de cada cierre de Motor. */
enum ClosureEventType {
    /** Cierre de un intento. */
    CHALLENGE_COMPLETED,
    /** Anulación de un intento abierto. */
    CHALLENGE_ABORTED,
    /** Reversión de un intento liquidado. */
    CHALLENGE_REVERSED,
    /** Rectificación de la nota de un intento. */
    CHALLENGE_RESULT_RECTIFIED
}
