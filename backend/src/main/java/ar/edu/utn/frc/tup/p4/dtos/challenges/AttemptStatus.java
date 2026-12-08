package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Resultado del intento, en {@code payload.result.status} de CHALLENGE_COMPLETED.
 * Ojo con el valor exacto: es {@code DISAPPROVE}, no {@code DISAPPROVED} — así
 * lo manda Motor, y Jackson mapea el string del JSON al nombre de la constante
 * tal cual, sin normalizar.
 */
public enum AttemptStatus {
    /** El alumno aprobó el intento. */
    APPROVED,
    /** El alumno no aprobó el intento. Nombre exacto de Motor: DISAPPROVE. */
    DISAPPROVE
}
