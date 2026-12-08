package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import java.util.Locale;

/**
 * Accounting events emitted by the coins ledger, resolved from the movement type
 * of each entry. The event type is chosen by the movement, never by the amount
 * sign: reversing a debit produces a positive amount and still MOVEMENT_REVERSED.
 */
public enum CoinLedgerEventType {

    /** A challenge credit was awarded to a student account. */
    BALANCE_CREDITED,
    /** A purchase, auction or collective goal debit was recorded. */
    BALANCE_DEBITED,
    /** An administrative reversal neutralized a previous coins entry. */
    MOVEMENT_REVERSED;

    /**
     * Resolves the accounting event of a persisted entry.
     * @param movement persisted movement type
     * @return matching event type
     * @throws IllegalArgumentException for an unknown movement
     */
    public static CoinLedgerEventType resolveFrom(CoinMovementType movement) {
        switch (movement) {
            case CHALLENGE_CREDIT:
            case CHALLENGE_BONUS_CREDIT:
            case CHALLENGE_ADJUSTMENT_CREDIT:
            case CHEST_REWARD_CREDIT:
            case CHEST_COIN_PRIZE_CREDIT:
            case CASINO_PAYOUT_CREDIT:
            case MANUAL_GRANT_CREDIT:
                return BALANCE_CREDITED;
            case DIRECT_PURCHASE_DEBIT:
            case AUCTION_WIN_DEBIT:
            case AUCTION_LOSING_BID_DEBIT:
            case COLLECTIVE_PURCHASE_DEBIT:
            case COLLECTIVE_FORFEIT_DEBIT:
            case CHALLENGE_ADJUSTMENT_DEBIT:
            case MANUAL_GRANT_DEBIT:
            case CASINO_BUY_IN_DEBIT:
                return BALANCE_DEBITED;
            case COINS_REVERSAL:
                return MOVEMENT_REVERSED;
            default:
                throw new IllegalArgumentException("No event for movement " + movement);
        }
    }

    @Override
    public String toString() {
        return name().toLowerCase(Locale.ROOT);
    }
}
