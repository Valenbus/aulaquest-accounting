package ar.edu.utn.frc.tup.p4.repositories.lives;

/**
 * Lo que reconstruye el ledger de vidas de una cuenta, con la misma regla que
 * sumQuantity, sumNetLivesLost y existsInitialCredit.
 * @param lives suma de todos los asientos
 * @param netLivesLost vidas deducidas por desafio menos las revertidas
 * @param initialized true si la cuenta tiene su INITIAL_CREDIT
 */
public record LivesLedgerSums(long lives, long netLivesLost, boolean initialized) {

    /** Una cuenta sin ningun asiento: no tiene historia que reconstruir. */
    public static final LivesLedgerSums EMPTY = new LivesLedgerSums(0, 0, false);
}
