package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;
import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;

import java.util.UUID;

/**
 * Propuesta de contrato, todavía sin implementación real. Espejo de
 * {@code LedgerWriteService} de monedas: inserta el asiento y publica
 * {@code LIFE_CREDITED} en la misma transacción — el caller nunca toca el
 * ledger ni el outbox directamente. Une un único método genérico por
 * {@code movementType}, en vez de uno por tipo de crédito, porque tanto la
 * recuperación por desafío como la compra directa (Mercado, fuera del
 * orquestador de desafíos) escriben el mismo tipo de asiento — ver
 * docs/accounting-modelo.md 4.a.b.a y 4.a.b.b.
 */
@SuppressWarnings("PMD.CommentSize")
public interface LivesLedgerWriteService {

    /**
     * Inserta un asiento de crédito ya calculado por el caller y publica
     * {@code LIFE_CREDITED} en la misma transacción. No valida ni trunca el
     * delta contra el máximo de PAR-12 — esa validación es responsabilidad de
     * quien la invoca (mismo criterio que {@code CoinsCreditServiceImpl}, que
     * valida el monto antes de llamar a {@code LedgerWriteService}).
     * @param accountId cuenta ya bloqueada por el caller
     * @param appliedDelta delta efectivamente aplicado a currentLives; puede ser 0
     * @param livesAfter currentLives resultante tras aplicar el delta
     * @param movementType CHALLENGE_RECOVERY_CREDIT o LIFE_PURCHASE_CREDIT; nunca un débito
     * @param sourceReferenceId challengeId (recuperación) u orderId (compra)
     * @param createdUser actor o proceso que genera el crédito
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordCreditEntry(UUID accountId, int appliedDelta, int livesAfter,
                                             LifeMovementType movementType, String sourceReferenceId,
                                             String createdUser);

    /**
     * Inserta el débito fijo de un desafío desaprobado ({@code quantity = -1})
     * y publica su evento en la misma transacción. El caller ya restó la vida
     * de {@code currentLives}/{@code totalLivesLost}; este método solo asienta
     * lo que ya pasó, igual que {@code recordCreditEntry} — ver
     * {@code LivesLedgerEntryEntity.challengeDeduct}.
     * @param accountId cuenta ya bloqueada por el caller
     * @param livesAfter currentLives resultante tras el débito
     * @param challengeId desafío que provocó la pérdida, usado como sourceReferenceId
     * @param createdUser actor o proceso que genera el débito
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordChallengeDeduct(UUID accountId, int livesAfter, String challengeId,
                                                 String createdUser);

    /**
     * Inserta el debito de un desafio desaprobado cuyo hold ya libero el job de
     * reservas trabadas (#588), con {@code quantity} -1 o 0, y publica su evento en la
     * misma transaccion. Como los demas, solo asienta lo que el caller ya hizo. Ver
     * {@code LivesLedgerEntryEntity.lateChallengeDeduct}.
     * @param accountId cuenta ya bloqueada por el caller
     * @param quantity -1, o 0 si no quedaba una vida libre
     * @param livesAfter currentLives resultante
     * @param challengeId intento que provoco la perdida, usado como sourceReferenceId
     * @param createdUser actor o proceso que genera el debito
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordLateChallengeDeduct(UUID accountId, int quantity, int livesAfter,
                                                     String challengeId, String createdUser);

    /**
     * Inserta el asiento compensatorio de una reversion y publica LIFE_MOVEMENT_REVERSED
     * en la misma transaccion. Como los demas, solo asienta: el caller ya bloqueo la
     * cuenta, valido la reversion y actualizo currentLives/totalLivesLost. La cantidad es
     * el cambio efectivo de vidas, truncado en el maximo de PAR-12. Ver
     * {@code LivesLedgerEntryEntity.reversal}. El caller corre en READ COMMITTED,
     * como todo flujo que bloquea la cuenta y despues lee: ver
     * {@code LivesLedgerRepository.findReversalOfForUpdate}.
     * @param original asiento revertido, de la cuenta ya bloqueada
     * @param quantity cambio efectivo de currentLives, opuesto al del original y no mayor
     * @param livesAfter currentLives resultante
     * @param actorId quien pidio la reversion
     * @param actorRole rol con el que la pidio
     * @param reason motivo, obligatorio
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordReversal(LivesLedgerEntryEntity original, int quantity, int livesAfter,
                                          UUID actorId, ActorRole actorRole, String reason);

    /**
     * Inserta el asiento de una rectificacion y publica LIFE_CREDITED o LIFE_DEBITED en
     * la misma transaccion. Solo asienta: el caller ya actualizo los contadores. Una
     * cantidad cero se asienta igual.
     * @param movementType uno de los cuatro tipos de ajuste de vidas
     * @param accountId cuenta ya bloqueada por el caller
     * @param quantity cambio efectivo de currentLives
     * @param livesAfter currentLives resultante
     * @param challengeId intento rectificado (id_attempt de Motor)
     * @param resultRevision revision de la rectificacion, para separar cada una (#456)
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordAdjustment(LifeMovementType movementType, UUID accountId, int quantity,
                                            int livesAfter, String challengeId, int resultRevision);

    /**
     * Inserta la reversion de una recuperacion que no dejo asiento (el alumno estaba en el
     * maximo) y publica LIFE_MOVEMENT_REVERSED sin asiento revertido. Quita una vida entera.
     * @param accountId cuenta ya bloqueada por el caller
     * @param livesAfter currentLives resultante
     * @param challengeId intento revertido (id_attempt de Motor)
     * @param actorId quien pidio la reversion
     * @param actorRole rol con el que la pidio
     * @param reason motivo, obligatorio
     * @return el asiento persistido
     */
    LivesLedgerEntryEntity recordReversalWithoutOriginal(UUID accountId, int livesAfter, String challengeId,
                                                         UUID actorId, ActorRole actorRole, String reason);
}
