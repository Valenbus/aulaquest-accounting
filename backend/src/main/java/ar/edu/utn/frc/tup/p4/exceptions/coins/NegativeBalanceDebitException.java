package ar.edu.utn.frc.tup.p4.exceptions.coins;

/**
 * An ordinary debit would leave the coins balance negative.
 * Raised when person 4 confirms a hold and the already-debited totalBalance is
 * below zero, an inconsistent state since reversals cannot uncover reserves.
 * Distinct from a technical failure so that person 4 applies its own policy.
 * No amount is adjusted here.
 */
public final class NegativeBalanceDebitException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates a negative-balance-debit error.
     * @param message reason why the debit was rejected
     */
    public NegativeBalanceDebitException(String message) {
        super(message);
    }
}
