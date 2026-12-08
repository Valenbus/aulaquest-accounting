package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * Side of the coins ledger a movement of a cohort is on. By entry it is the sign of the coins
 * entry; with whole transactions, the sign of the net coins of the transaction. A movement without
 * coins is on neither side.
 */
public enum CoinsDirection {
    /** Adds coins: an amount above zero. */
    CREDIT,
    /** Takes coins: an amount below zero. */
    DEBIT
}
