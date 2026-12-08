package ar.edu.utn.frc.tup.p4.dtos.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LifeMovementType;

/**
 * Eventos contables del ledger de vidas (accounting-modelo.md, 2.b.b). Se
 * resuelven por el tipo de movimiento, nunca por el signo: una reversion
 * positiva sigue siendo LIFE_MOVEMENT_REVERSED.
 */
public enum LifeLedgerEventType {

    /** Credito inicial, por recuperacion, por compra o por rectificacion. */
    LIFE_CREDITED,
    /** Perdida de una vida por desafio desaprobado o por rectificacion. */
    LIFE_DEBITED,
    /** Asiento compensatorio de una reversion. */
    LIFE_MOVEMENT_REVERSED;

    /**
     * Resuelve el evento contable de un asiento.
     * @param movement tipo de movimiento del asiento
     * @return evento que corresponde publicar
     * @throws IllegalArgumentException si falta el tipo de movimiento
     */
    public static LifeLedgerEventType resolveFrom(LifeMovementType movement) {
        if (movement == null) {
            throw new IllegalArgumentException("A lives movement type is required");
        }
        return switch (movement) {
            case INITIAL_CREDIT, CHALLENGE_RECOVERY_CREDIT, LIFE_PURCHASE_CREDIT,
                    CHALLENGE_LOSS_ADJUSTMENT_CREDIT, CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT -> LIFE_CREDITED;
            case CHALLENGE_DEDUCT, CHALLENGE_LOSS_ADJUSTMENT_DEBIT, CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT ->
                    LIFE_DEBITED;
            case LIFE_REVERSAL -> LIFE_MOVEMENT_REVERSED;
        };
    }
}
