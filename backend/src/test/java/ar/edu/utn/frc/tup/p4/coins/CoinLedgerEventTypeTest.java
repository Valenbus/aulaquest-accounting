package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerEventType;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;

/** Movement type to accounting event mapping of the coins ledger. */
class CoinLedgerEventTypeTest {

    @Test
    void collectivePurchaseDebitEmitsBalanceDebited() {
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.COLLECTIVE_PURCHASE_DEBIT));
    }

    @Test
    void collectiveForfeitDebitEmitsBalanceDebited() {
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.COLLECTIVE_FORFEIT_DEBIT));
    }

    @Test
    void auctionLosingBidDebitEmitsBalanceDebited() {
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.AUCTION_LOSING_BID_DEBIT));
    }

    @Test
    void theLegacyCasinoTypesStillResolveToTheirEvents() {
        // Legacy: casino feature removed; the types stay to read historical rows.
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.CASINO_BUY_IN_DEBIT));
        assertEquals(CoinLedgerEventType.BALANCE_CREDITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.CASINO_PAYOUT_CREDIT));
    }

    @Test
    void everyMovementTypeResolvesToAnEvent() {
        for (CoinMovementType movement : CoinMovementType.values()) {
            assertDoesNotThrow(() -> CoinLedgerEventType.resolveFrom(movement), movement.name());
        }
    }

    @Test
    void everyDebitTypeResolvesToBalanceDebited() {
        for (CoinDebitType debit : CoinDebitType.values()) {
            assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                    CoinLedgerEventType.resolveFrom(debit.toMovementType()), debit.name());
        }
    }
    @Test
    void challengeAdjustmentCreditEmitsBalanceCredited() {
        assertEquals(CoinLedgerEventType.BALANCE_CREDITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.CHALLENGE_ADJUSTMENT_CREDIT));
    }

    @Test
    void challengeAdjustmentDebitEmitsBalanceDebited() {
        assertEquals(CoinLedgerEventType.BALANCE_DEBITED,
                CoinLedgerEventType.resolveFrom(CoinMovementType.CHALLENGE_ADJUSTMENT_DEBIT));
    }
}
