package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Agrupa los datos de un intento liquidado (CHALLENGE_COMPLETED) para pasarlos
 * como un único parámetro a {@link ar.edu.utn.frc.tup.p4.services.challenges.ChallengeResolutionService#resolveAttempt}.
 * Existe solo para cumplir {@code ParameterNumber} de Checkstyle (máximo 7); no
 * agrega ninguna validación ni comportamiento propio — es un agrupador, no un
 * DTO de transporte (el handler de challenges.events lee el payload de Motor y
 * arma este comando).
 * @param eventId identificador del evento CHALLENGE_COMPLETED, usado para idempotencia
 * @param producer servicio emisor según el sobre, registrado junto con la idempotencia
 * @param studentId alumno dueño del intento (id externo de Cursos)
 * @param courseId curso al que pertenece el intento (id externo de Cursos)
 * @param challengeId desafío liquidado (id externo de Motor)
 * @param challengeType NORMAL/LLM/LIVES; decide a qué rama se rutea
 * @param verdict APPROVED o DISAPPROVE
 * @param coinsAwarded monto de monedas del intento; 0 es normal en DISAPPROVE.
 *                     Un LLM APPROVED nunca acredita, sea cual sea el monto.
 *                     Un NORMAL APPROVED con 0 se liquida sin acreditar. Null
 *                     es un APPROVED sin monto: el crédito lo rechaza
 * @param substractLife si Motor marcó que correspondería restar una vida; siempre
 *                      false cuando {@code status} es APPROVED (invariante garantizado
 *                      por Motor, no se usa para decidir nada en esa rama)
 * @param consumedItemIds ítems reservados que se consumieron en este intento
 * @param addLife si Motor marcó que correspondería sumar una vida; solo se controla
 *                (auditoría), nunca decide: la recuperación la decide {@code verdict}
 * @param unreadableFlags nombres de las banderas (subtractLive, addLive) que
 *                        llegaron con un tipo que no es booleano; se leyeron como false
 * @param bonusCoins parte de {@code coinsAwarded} que vino de bonos (meta diaria, rachas);
 *                   cero (nunca null) si Motor no la informó. Ya está dentro del total
 * @param bonusesUnreadable si {@code bonuses} llegó pero no se pudo leer; se leyó como cero
 */
@SuppressWarnings("PMD.CommentSize")
public record ChallengeAttemptCommand(String eventId, String producer, String studentId, String courseId,
                                      String challengeId, ChallengeType challengeType, AttemptStatus verdict,
                                      BigDecimal coinsAwarded, boolean substractLife, List<UUID> consumedItemIds,
                                      boolean addLife, List<String> unreadableFlags, BigDecimal bonusCoins,
                                      boolean bonusesUnreadable) implements ClosureIdentity {

    /** Copia defensiva de las banderas ilegibles; null vale lista vacía. */
    public ChallengeAttemptCommand {
        unreadableFlags = copyOrEmpty(unreadableFlags);
    }

    private static List<String> copyOrEmpty(List<String> flags) {
        return flags == null ? List.of() : List.copyOf(flags);
    }
}
