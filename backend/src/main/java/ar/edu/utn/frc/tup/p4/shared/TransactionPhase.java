package ar.edu.utn.frc.tup.p4.shared;

/**
 * What a ledger entry was part of (#456). The entries of one account that share
 * a phase and a reference make one transaction: an order, the closure of an
 * attempt, a rectification or a reversal. Same phases as the professor's table
 * in the front ({@code movement-transactions.ts}).
 */
public enum TransactionPhase {
    /** A Mercado order: the coins it cost and the item or life it gave. */
    ORDER,
    /**
     * The closure of a Motor attempt: its coins, its life and the charges it
     * spent.
     */
    ATTEMPT,
    /**
     * One rectification of the grade of an attempt; each revision is a
     * transaction of its own.
     */
    FIX,
    /**
     * A reversal: it keeps the reference of what it undoes, an order or an
     * attempt.
     */
    UNDO,
    /** An entry that joins nothing: it is a transaction by itself. */
    STANDALONE
}
