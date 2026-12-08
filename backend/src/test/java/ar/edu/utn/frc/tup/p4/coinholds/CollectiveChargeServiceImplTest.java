package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinsLedgerLookupImpl;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveSettlement;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CollectiveChargeServiceImpl;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * How a contribution was charged, read back from the ledger (HU134): the hold does not keep the
 * settlement, the type of its debit entry does.
 */
class CollectiveChargeServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String GOAL = UUID.randomUUID().toString();

    private final CoinsLedgerRepository ledger = mock(CoinsLedgerRepository.class);
    private final CollectiveChargeServiceImpl service =
            new CollectiveChargeServiceImpl(mock(HoldTransactionService.class), new CoinsLedgerLookupImpl(ledger));

    @Test
    @DisplayName("Un COLLECTIVE_PURCHASE_DEBIT es una meta cumplida")
    void aPurchaseDebitIsAReachedGoal() {
        when(ledger.findMovementTypesByReference(ACCOUNT, GOAL))
                .thenReturn(List.of(CoinMovementType.COLLECTIVE_PURCHASE_DEBIT));

        assertEquals(Optional.of(CollectiveSettlement.GOAL_REACHED), service.chargedSettlementOf(ACCOUNT, GOAL));
    }

    @Test
    @DisplayName("Un COLLECTIVE_FORFEIT_DEBIT es una meta perdida")
    void aForfeitDebitIsAForfeitedGoal() {
        when(ledger.findMovementTypesByReference(ACCOUNT, GOAL))
                .thenReturn(List.of(CoinMovementType.COLLECTIVE_FORFEIT_DEBIT));

        assertEquals(Optional.of(CollectiveSettlement.GOAL_FORFEITED), service.chargedSettlementOf(ACCOUNT, GOAL));
    }

    @Test
    @DisplayName("Sin debito colectivo para esa meta no hay settlement, aunque haya otros asientos")
    void withoutACollectiveDebitThereIsNoSettlement() {
        when(ledger.findMovementTypesByReference(ACCOUNT, GOAL))
                .thenReturn(List.of(CoinMovementType.CHALLENGE_CREDIT));

        assertEquals(Optional.empty(), service.chargedSettlementOf(ACCOUNT, GOAL));
    }
}
