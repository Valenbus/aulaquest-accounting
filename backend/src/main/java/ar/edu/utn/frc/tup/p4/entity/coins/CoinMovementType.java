package ar.edu.utn.frc.tup.p4.entity.coins;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;

/** Types of coins ledger movements; each one carries a fixed meaning and sign. */
public enum CoinMovementType {
    /** Positive credit awarded by an approved challenge. */
    CHALLENGE_CREDIT,
    /** Positive credit of the part of an attempt's coins that came from bonuses (#585). */
    CHALLENGE_BONUS_CREDIT,
    /** Positive credit of a chest minigame win, validated by the chest backend. */
    CHEST_REWARD_CREDIT,
    /** Positive credit of the coins a chest bought in Market's store gave (#419). */
    CHEST_COIN_PRIZE_CREDIT,
    /** Negative debit of a direct purchase that person 4 already confirmed. */
    DIRECT_PURCHASE_DEBIT,
    /** Negative debit of a won auction that person 4 already confirmed. */
    AUCTION_WIN_DEBIT,
    /** Negative debit of a losing bid in an auction where losing bids pay. */
    AUCTION_LOSING_BID_DEBIT,
    /** Negative debit of a collective goal that was met. */
    COLLECTIVE_PURCHASE_DEBIT,
    /** Negative debit of a collective goal that failed and forfeits coins. */
    COLLECTIVE_FORFEIT_DEBIT,
    /** Positive adjustment of an attempt whose result a professor rectified. */
    CHALLENGE_ADJUSTMENT_CREDIT,
    /** Negative adjustment of an attempt whose result a professor rectified. */
    CHALLENGE_ADJUSTMENT_DEBIT,
    /** Positive credit a person decided by hand, with a reason. */
    MANUAL_GRANT_CREDIT,
    /** Negative debit a person decided by hand, with a reason. */
    MANUAL_GRANT_DEBIT,
    /**
     * Negative debit of the coins taken into a casino room (#503).
     * Legacy: casino feature removed; kept to read historical rows.
     */
    CASINO_BUY_IN_DEBIT,
    /**
     * Positive credit of the coins left when leaving a casino room (#503).
     * Legacy: casino feature removed; kept to read historical rows.
     */
    CASINO_PAYOUT_CREDIT,
    /** Compensating entry, exactly opposite to the original entry that it mirrors. */
    COINS_REVERSAL;

    /** @return whether a person decided this movement by hand */
    public boolean isManualGrant() {
        return this == MANUAL_GRANT_CREDIT || this == MANUAL_GRANT_DEBIT;
    }

    /**
     * Transaction phase (#456). No default: a new type states its own.
     * The chest prize is the minigame's, never an order: it stands alone.
     * The store chest prize (#419) has its own type, in ORDER.
     * So do the legacy casino buy-in and payout (#503), kept to read historical rows.
     * @return the phase
     */
    public TransactionPhase transactionPhase() {
        return switch (this) {
            case DIRECT_PURCHASE_DEBIT, AUCTION_WIN_DEBIT, AUCTION_LOSING_BID_DEBIT, COLLECTIVE_PURCHASE_DEBIT,
                    COLLECTIVE_FORFEIT_DEBIT, CHEST_COIN_PRIZE_CREDIT, CASINO_BUY_IN_DEBIT,
                    CASINO_PAYOUT_CREDIT -> TransactionPhase.ORDER;
            case CHALLENGE_CREDIT, CHALLENGE_BONUS_CREDIT -> TransactionPhase.ATTEMPT;
            case CHALLENGE_ADJUSTMENT_CREDIT, CHALLENGE_ADJUSTMENT_DEBIT -> TransactionPhase.FIX;
            case COINS_REVERSAL -> TransactionPhase.UNDO;
            case CHEST_REWARD_CREDIT, MANUAL_GRANT_CREDIT, MANUAL_GRANT_DEBIT -> TransactionPhase.STANDALONE;
        };
    }
}
