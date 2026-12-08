package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;

/** Subset of {@link CoinMovementType} accepted by {@code appendDebitEntry}. */
public enum CoinDebitType {
    /** Debit of a direct purchase, always recorded as a negative amount. */
    DIRECT_PURCHASE_DEBIT(CoinMovementType.DIRECT_PURCHASE_DEBIT),
    /** Debit of a won auction, always recorded as a negative amount. */
    AUCTION_WIN_DEBIT(CoinMovementType.AUCTION_WIN_DEBIT),
    /** Debit of a losing bid in an auction where losing bids pay, negative amount. */
    AUCTION_LOSING_BID_DEBIT(CoinMovementType.AUCTION_LOSING_BID_DEBIT),
    /** Debit of a met collective goal, always recorded as a negative amount. */
    COLLECTIVE_PURCHASE_DEBIT(CoinMovementType.COLLECTIVE_PURCHASE_DEBIT),
    /** Debit of a failed collective goal that forfeits coins, negative amount. */
    COLLECTIVE_FORFEIT_DEBIT(CoinMovementType.COLLECTIVE_FORFEIT_DEBIT);

    /** Ledger type that this debit contract maps to. */
    private final CoinMovementType movementType;

    /**
     * Binds a debit contract to its ledger movement type.
     * @param ledgerType fixed movement type for this debit
     */
    CoinDebitType(CoinMovementType ledgerType) {
        this.movementType = ledgerType;
    }

    /** @return fixed movement type used to write the compensating ledger entry */
    public CoinMovementType toMovementType() {
        return movementType;
    }
}
