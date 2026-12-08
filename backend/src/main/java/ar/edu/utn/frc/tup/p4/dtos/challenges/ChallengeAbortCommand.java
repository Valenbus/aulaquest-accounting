package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * Agrupa los datos de un intento anulado (CHALLENGE_ABORTED) para pasarlos
 * como un único parámetro a {@link ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService#resolveAbortedAttempt}.
 * <p>Contrato confirmado con Motor (G09, 2026-09-27): un {@code CHALLENGE_ABORTED}
 * nunca mueve recursos — solo se anula un intento que todavía no cerró, así que
 * nunca hay monedas ni vidas que revertir.
 * Lo único que hace falta acá es liberar el life_hold PENDING y los ítems RESERVED
 * de ese intento — ver {@link ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService}.
 * @param eventId identificador del evento CHALLENGE_ABORTED, usado para idempotencia
 * @param producer servicio emisor según el sobre, registrado junto con la idempotencia
 * @param studentId alumno dueño del intento anulado (id externo de Cursos)
 * @param courseId curso al que pertenece el intento (id externo de Cursos)
 * @param challengeId desafío anulado (id externo de Motor)
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeAbortCommand(String eventId, String producer, String studentId, String courseId,
                                    String challengeId) implements ClosureIdentity {
}
