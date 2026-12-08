package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.AuctionSettlement;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldOrderTypeException;

/**
 * Debit type of a hold confirmed one by one (confirmHold).
 *
 * <p>The order type decides it, except for an auction bid with a
 * settlement (#453). A collective goal never comes this way.</p>
 */
final class HoldDebitTypes {

    private HoldDebitTypes() {
    }

    /**
     * Picks the debit type, or rejects a settlement on a hold of another type.
     * @param hold locked hold to charge
     * @param settlement how the auction ended; null when Market did not say
     * @return the debit type written in the ledger
     * @throws InvalidHoldOrderTypeException for a collective contribution, or
     *         for a settlement on a hold that is not an AUCTION_BID
     */
    static CoinDebitType of(CoinHoldEntity hold, AuctionSettlement settlement) {
        HoldOrderType orderType = hold.getOrderType();
        // A settlement on a direct purchase is a Market error: rejected,
        // never ignored, so the debit is never mislabelled.
        if (settlement != null && orderType != HoldOrderType.AUCTION_BID) {
            throw new InvalidHoldOrderTypeException(hold.getId(), orderType);
        }
        return switch (orderType) {
            case DIRECT_PURCHASE -> CoinDebitType.DIRECT_PURCHASE_DEBIT;
            // Legacy: casino feature removed. Its debit is no longer written, so a historical
            // casino hold can only be released or expire, never confirmed.
            case CASINO_BUY_IN -> throw new InvalidHoldOrderTypeException(hold.getId(), orderType);
            // Without a settlement a confirmed bid is the winner's.
            case AUCTION_BID -> settlement == null
                    ? CoinDebitType.AUCTION_WIN_DEBIT : settlement.toDebitType();
            // Charged as a whole by its settlement, never here: see
            // CollectiveSettlement.toDebitType.
            case COLLECTIVE_PURCHASE ->
                    throw new InvalidHoldOrderTypeException(hold.getId(), orderType);
        };
    }
}
