package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAbortCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeAttemptCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeInvalidPayloadCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeTechnicalFailureCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeRectificationRejectionCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalCommand;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeReversalRejectionCommand;

/**
 * Orquesta la liquidación de desafíos: quién decide que un intento ya se
 * resolvió (a partir de CHALLENGE_COMPLETED de Motor) y en qué orden se
 * coordinan monedas, vidas e ítems para asentar esa liquidación. No decide
 * CÓMO se acredita cada dominio — eso es de personas 2, 3, 5 y 6, a través
 * de sus métodos públicos.
 * <p>Único punto de entrada para liquidación: {@code ChallengeEventsInboundHandler}
 * lee el payload de CHALLENGE_COMPLETED y llama siempre a {@link #resolveAttempt},
 * sin ninguna decisión de negocio propia. La ramificación por
 * {@code challengeType}/{@code status} es de este servicio, no del handler.
 * <p>{@link #resolveAbortedAttempt} es el equivalente para CHALLENGE_ABORTED. Contrato
 * confirmado con Motor (G09, 2026-09-27): un intento anulado nunca movió recursos
 * (no se liquidó todavía), así que no hay nada que revertir — solo libera el
 * life_hold PENDING y los ítems RESERVED de ese intento.
 * <p>Cada intento se cierra una sola vez por cuenta: el primer cierre procesado,
 * completado o anulado, queda en challenge_settlements y decide el rechazo de
 * cualquier otro.
 */
@SuppressWarnings("PMD.CommentSize")
public interface ChallengeResolutionService {

    /**
     * Procesa un intento liquidado. Rutea internamente:
     * <ul>
     *   <li>{@code challengeType} NORMAL/LLM y {@code status} APPROVED → liquidación
     *       aprobada (monedas + vida + ítems, todo o nada).</li>
     *   <li>{@code challengeType} NORMAL/LLM y {@code status} DISAPPROVE → liquidación
     *       desaprobada (vida + ítems, sin monedas).</li>
     *   <li>{@code challengeType} LIVES → recuperación de vida (solo vida, si aprueba;
     *       no-op si no aprueba).</li>
     * </ul>
     * Idempotente por {@code eventId}: una reentrega del mismo evento no vuelve a
     * invocar a ningún colaborador ni genera un segundo efecto. Un segundo cierre del
     * mismo intento con otro {@code eventId} se rechaza: cada intento se cierra una
     * sola vez por cuenta (challenge_settlements). Si el intento no se puede procesar
     * por un motivo de negocio (intento ya liquidado o anulado, hold inválido, cuenta
     * inexistente/inactiva, monto de monedas inválido), publica {@code LIQUIDATION_REJECTED}
     * en vez de propagar la excepción; cualquier otra excepción se trata como fallo
     * técnico transitorio.
     * @param command datos del intento liquidado, ver {@link ChallengeAttemptCommand}
     */
    void resolveAttempt(ChallengeAttemptCommand command);

    /**
     * Rechaza un CHALLENGE_COMPLETED con campos de Motor que faltan o están mal
     * formados: {@code challengeType}, {@code result.status}, {@code resources},
     * {@code resources.coins} o {@code resources.activeItem}. Solo la identidad
     * rota va al DLT.
     * El handler lo detecta al leer el payload, antes de tocar la base, así que no hay
     * nada que revertir: en una transacción propia registra la idempotencia y publica
     * {@code LIQUIDATION_REJECTED} con el motivo {@code INVALID_PAYLOAD} y la lista
     * {@code invalidFields}, sin reintentos ni DLT. Es terminal para ese {@code eventId}.
     * Idempotente por {@code eventId}: una reentrega no publica un segundo rechazo.
     * @param command identidad del intento y campos inválidos, ver {@link ChallengeInvalidPayloadCommand}
     */
    void rejectInvalidPayload(ChallengeInvalidPayloadCommand command);

    /**
     * Procesa la anulación de un intento (CHALLENGE_ABORTED): un intento que se
     * cerró sin liquidarse (anulado por un profesor, o el corrector no respondió
     * a tiempo). Bloquea la cuenta, libera el life_hold PENDING de ese
     * {@code challengeId} (motivo {@code CHALLENGE_ABORTED}) y devuelve a
     * su fila los ítems que habían quedado RESERVED para ese intento. Si no hay
     * life_hold PENDING, solo devuelve los ítems. Nunca
     * toca coins_ledgers ni lives_ledgers — Motor garantiza que un intento
     * anulado nunca acreditó ni descontó nada.
     * Idempotente por {@code eventId}, igual que {@link #resolveAttempt}. Una anulación
     * de un intento que ya tiene un cierre en esa cuenta (liquidado o anulado), con
     * otro {@code eventId}, publica {@code LIQUIDATION_REJECTED}.
     * @param command datos de la anulación, ver {@link ChallengeAbortCommand}
     */
    void resolveAbortedAttempt(ChallengeAbortCommand command);

    /**
     * Revierte un intento ya liquidado (CHALLENGE_REVERSED): un profesor lo invalida o lo
     * cancela y Motor lo avisa. Monedas, vida e ítems se revierten juntos, en la misma
     * transacción: si algo se rechaza no queda nada escrito. Accounting no calcula montos:
     * valida que lo que repite Motor coincida con lo asentado en el cierre original, e ignora
     * el motivo y el actor al comparar. Responde {@code LIQUIDATION_REVERSED}, o
     * {@code LIQUIDATION_REVERSAL_REJECTED} con el motivo si no se puede, sin reintentos
     * ni DLT. Idempotente por {@code eventId}. Un intento se revierte una sola vez.
     * @param command cierre repetido por Motor y quién pidió la reversión
     */
    void reverseSettledAttempt(ChallengeReversalCommand command);

    /**
     * Rechaza un CHALLENGE_REVERSED que no se puede aplicar y se detecta al leerlo, antes de
     * tocar la base: el actor, el motivo o un campo del cierre. En una transacción propia
     * registra la idempotencia y publica {@code LIQUIDATION_REVERSAL_REJECTED}, sin reintentos
     * ni DLT. Idempotente por {@code eventId}.
     * @param command identidad del intento, el motivo del rechazo y los campos inválidos
     */
    void rejectReversal(ChallengeReversalRejectionCommand command);

    /**
     * Ajusta un intento ya liquidado cuyo resultado rectificó un profesor
     * (CHALLENGE_RESULT_RECTIFIED). Si el veredicto cambia, asienta la diferencia de monedas y
     * mueve la vida, el escudo y sus cargas. Guarda la revisión aplicada.
     * Responde {@code LIQUIDATION_ADJUSTED} (también si no hubo movimiento), o
     * {@code LIQUIDATION_ADJUSTMENT_REJECTED} con el motivo si no se puede, sin reintentos ni
     * DLT. Idempotente por {@code eventId}, también tras un rechazo.
     * @param command revisión y total de monedas que informa Motor
     */
    void rectifyResult(ChallengeRectificationCommand command);

    /**
     * Rechaza un CHALLENGE_RESULT_RECTIFIED con la revisión o el total de monedas inválidos, que
     * se detecta al leerlo, antes de tocar la base. En una transacción propia registra la
     * idempotencia y publica {@code LIQUIDATION_ADJUSTMENT_REJECTED} con {@code INVALID_PAYLOAD},
     * sin reintentos ni DLT. Idempotente por {@code eventId}.
     * @param command identidad del intento y los campos inválidos
     */
    void rejectRectification(ChallengeRectificationRejectionCommand command);

    /**
     * Responde a un CHALLENGE_COMPLETED o un CHALLENGE_ABORTED que agotó los reintentos por una
     * falla técnica: en una transacción propia publica {@code LIQUIDATION_REJECTED} con
     * {@code TECHNICAL_FAILURE}. No escribe nada más y <b>no registra el {@code eventId}</b>:
     * Motor reenvía el cierre con el mismo id, que tiene que procesarse como uno nuevo.
     * @param command identidad del cierre
     */
    void rejectClosureTechnicalFailure(ChallengeTechnicalFailureCommand command);

    /**
     * Responde a un CHALLENGE_RESULT_RECTIFIED que agotó los reintentos: publica
     * {@code LIQUIDATION_ADJUSTMENT_REJECTED} con {@code TECHNICAL_FAILURE}, sin registrar el
     * {@code eventId}. Motor reenvía con otro {@code eventId} y la misma revisión.
     * @param command identidad del intento y revisión, si se pudo leer
     */
    void rejectRectificationTechnicalFailure(ChallengeTechnicalFailureCommand command);
}
