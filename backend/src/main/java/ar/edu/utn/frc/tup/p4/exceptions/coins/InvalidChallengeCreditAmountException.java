package ar.edu.utn.frc.tup.p4.exceptions.coins;

/**
 * The challenge credit amount is not a valid positive magnitude.
 * Public, typed exception that person 7 translates to LIQUIDATION_REJECTED with
 * reason INVALID_COINS_AWARDED. Any other exception type arriving at person 7
 * is treated as a technical failure and the message is retried.
 */
public final class InvalidChallengeCreditAmountException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an invalid-challenge-credit error.
     * @param message reason why the amount was rejected
     */
    public InvalidChallengeCreditAmountException(String message) {
        super(message);
    }
}
