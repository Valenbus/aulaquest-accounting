package ar.edu.utn.frc.tup.p4.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinReversalEventType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The enum constants are the published eventType values: renaming one changes the contract. */
class CoinReversalEventTypeTest {

    @Test
    void theConstantNamesAreTheEventTypesOfTheContract() {
        assertEquals("COIN_LEDGER_REVERSAL_REQUESTED", CoinReversalEventType.COIN_LEDGER_REVERSAL_REQUESTED.name());
        assertEquals("COIN_LEDGER_REVERSAL_COMPLETED", CoinReversalEventType.COIN_LEDGER_REVERSAL_COMPLETED.name());
        assertEquals("COIN_LEDGER_REVERSAL_REJECTED", CoinReversalEventType.COIN_LEDGER_REVERSAL_REJECTED.name());
        assertEquals(3, CoinReversalEventType.values().length);
    }
}
