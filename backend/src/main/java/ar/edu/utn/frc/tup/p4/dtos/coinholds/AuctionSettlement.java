package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;

/**
 * How an auction ended for the bidder whose hold Market confirms (#453).
 *
 * <p>Optional in HOLD_CONFIRM_REQUESTED and only for an AUCTION_BID hold.
 * Without it a bid is charged as a won auction, as before.</p>
 */
public enum AuctionSettlement {
    /** The bidder won: the hold pays for the item. */
    AUCTION_WON(CoinDebitType.AUCTION_WIN_DEBIT),
    /** The bidder lost an auction where losing bids pay. */
    AUCTION_LOST(CoinDebitType.AUCTION_LOSING_BID_DEBIT);

    /** Debit written for a bid charged this way. */
    private final CoinDebitType debitType;

    AuctionSettlement(CoinDebitType debit) {
        this.debitType = debit;
    }

    /** @return the debit type written in the ledger for this outcome */
    public CoinDebitType toDebitType() {
        return debitType;
    }
}
