package ar.edu.utn.frc.tup.p4.entity.lives;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;

/**
 * Tipo de movimiento de un asiento de vidas. Fija el signo esperado de la
 * cantidad y el evento contable que se publica por el asiento.
 */
public enum LifeMovementType {

    /** Credito por superar un desafio de recuperacion: siempre +1. */
    CHALLENGE_RECOVERY_CREDIT,

    /** Credito por compra en Mercado: el delta aplicado, cero o mas. */
    LIFE_PURCHASE_CREDIT,

    /** Debito por desafio desaprobado (ya aplicado por reservas): -1. */
    CHALLENGE_DEDUCT,

    /** Compensatorio: va en sentido contrario al original, truncado en el maximo. */
    LIFE_REVERSAL,

    /** Asiento inicial de la cuenta: initialLives de PAR-12, cero o mas. */
    INITIAL_CREDIT,

    /** Rectificacion a desaprobado sin escudo: se pierde la vida (-1, o 0). */
    CHALLENGE_LOSS_ADJUSTMENT_DEBIT,

    /** Rectificacion a aprobado: vuelve la vida perdida, hasta el maximo. */
    CHALLENGE_LOSS_ADJUSTMENT_CREDIT,

    /** Rectificacion de una recuperacion a desaprobado: se quita la vida. */
    CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT,

    /** Rectificacion de una recuperacion a aprobado: se acredita una vida. 0 o +1. */
    CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT;

    /**
     * Transaction phase (#456). No default: a new type states its own.
     * @return the phase
     */
    public TransactionPhase transactionPhase() {
        return switch (this) {
            case LIFE_PURCHASE_CREDIT -> TransactionPhase.ORDER;
            case CHALLENGE_DEDUCT, CHALLENGE_RECOVERY_CREDIT -> TransactionPhase.ATTEMPT;
            case CHALLENGE_LOSS_ADJUSTMENT_DEBIT, CHALLENGE_LOSS_ADJUSTMENT_CREDIT,
                 CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT, CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT -> TransactionPhase.FIX;
            case LIFE_REVERSAL -> TransactionPhase.UNDO;
            case INITIAL_CREDIT -> TransactionPhase.STANDALONE;
        };
    }
}
