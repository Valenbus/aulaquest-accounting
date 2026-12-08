package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * Why a chest coins prize (#419) was not credited. Each one is final: retrying never changes it,
 * so the message goes to market.events.DLT with this code (option A, agreed on 2026-11-08).
 */
@SuppressWarnings("PMD.CommentSize") // documents the DLT codes Market reads
public enum ChestCoinPrizeRejectionReason {
    /** No account for that student in that cohort, inside the organization of the message. */
    ACCOUNT_NOT_FOUND,
    /** The account was closed between the chest charge and the prize. */
    ACCOUNT_INACTIVE,
    /** The order charged no DIRECT_PURCHASE_DEBIT in that account. */
    PURCHASE_NOT_FOUND
}
