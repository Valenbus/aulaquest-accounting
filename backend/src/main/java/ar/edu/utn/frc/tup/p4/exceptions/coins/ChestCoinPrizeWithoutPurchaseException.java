package ar.edu.utn.frc.tup.p4.exceptions.coins;

/**
 * A chest coins prize names an order that charged nothing in that account: there is no
 * DIRECT_PURCHASE_DEBIT of the order, so the prize is not credited. Market publishes the prize
 * only after HOLD_CONFIRMED, so this is a data error, never a race.
 */
@SuppressWarnings("PMD.CommentSize") // says why it is never a race
public final class ChestCoinPrizeWithoutPurchaseException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the error.
     * @param orderId order the prize names
     */
    public ChestCoinPrizeWithoutPurchaseException(String orderId) {
        super("The order " + orderId + " charged no chest purchase in this account");
    }
}
