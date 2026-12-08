package ar.edu.utn.frc.tup.p4.dtos.lives;

/**
 * Motivos de LIFE_PURCHASE_REJECTED. Son los mismos nombres que usa HOLD_REJECTED
 * para la cuenta: una compra ya cobrada no se acredita sobre una cuenta que no
 * existe o esta dada de baja.
 */
public enum LifePurchaseRejectionReason {

    /** No hay cuenta para el studentId y courseId del evento. */
    ACCOUNT_NOT_FOUND,

    /** La cuenta existe pero esta dada de baja. */
    ACCOUNT_INACTIVE,

    /** Falla tecnica tras los reintentos: no se acredito nada, se puede reenviar. */
    TECHNICAL_FAILURE
}
