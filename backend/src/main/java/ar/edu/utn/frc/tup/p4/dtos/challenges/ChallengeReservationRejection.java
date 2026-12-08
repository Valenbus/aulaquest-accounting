package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Rechazo de {@code POST .../challenge-reservations}, en la forma fija del
 * contrato con Motor (no el {@code ErrorApi}). Motor decide por reason.
 * @param reason motivo, p. ej. {@code INSUFFICIENT_LIVES}; nunca cambia
 * @param code código del contrato común de errores (#247)
 * @param message texto para logs/debug, no para lógica de negocio
 */
public record ChallengeReservationRejection(String reason, String code, String message) {
}
