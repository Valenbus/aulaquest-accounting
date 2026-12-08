package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.services.impl.coinholds.CoinHoldLookupImpl;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrder;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOwner;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryPurchaseAdapter;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort.PurchaseStatus;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** How the coin hold of an order is read as the payment status of an item. */
class InventoryPurchaseAdapterTest {

    private static final UUID ACCOUNT = UUID.fromString("00000000-0000-4000-8000-0000000000a1");
    private static final String ORDER = "11111111-1111-4111-8111-111111111111";

    private final CoinHoldRepository holds = mock(CoinHoldRepository.class);
    private final InventoryPurchaseAdapter adapter = new InventoryPurchaseAdapter(new CoinHoldLookupImpl(holds), true);

    @Test
    @DisplayName("a COMMITTED hold is a confirmed purchase")
    void aCommittedHoldIsConfirmed() {
        CoinHoldEntity hold = hold();
        hold.commit("tester");
        when(holds.findByAccountAndOrder(ACCOUNT, ORDER)).thenReturn(Optional.of(hold));

        assertEquals(PurchaseStatus.CONFIRMED, adapter.statusOf(ACCOUNT, ORDER));
    }

    @Test
    @DisplayName("a PENDING hold is not confirmed yet")
    void aPendingHoldIsNotConfirmed() {
        when(holds.findByAccountAndOrder(ACCOUNT, ORDER)).thenReturn(Optional.of(hold()));

        assertEquals(PurchaseStatus.NOT_CONFIRMED, adapter.statusOf(ACCOUNT, ORDER));
    }

    @Test
    @DisplayName("a RELEASED hold is not confirmed: the purchase did not complete")
    void aReleasedHoldIsNotConfirmed() {
        CoinHoldEntity hold = hold();
        hold.release(HoldReleaseReason.TTL_EXPIRED, "tester");
        when(holds.findByAccountAndOrder(ACCOUNT, ORDER)).thenReturn(Optional.of(hold));

        assertEquals(PurchaseStatus.NOT_CONFIRMED, adapter.statusOf(ACCOUNT, ORDER));
    }

    @Test
    @DisplayName("an order without a hold is unknown")
    void anOrderWithoutAHoldIsUnknown() {
        when(holds.findByAccountAndOrder(ACCOUNT, ORDER)).thenReturn(Optional.empty());

        assertEquals(PurchaseStatus.UNKNOWN, adapter.statusOf(ACCOUNT, ORDER));
    }

    @Test
    @DisplayName("with the rule off every purchase is confirmed and no hold is read")
    void withTheRuleOffEveryPurchaseIsConfirmed() {
        InventoryPurchaseAdapter off = new InventoryPurchaseAdapter(new CoinHoldLookupImpl(holds), false);

        assertEquals(PurchaseStatus.CONFIRMED, off.statusOf(ACCOUNT, ORDER));
        verifyNoInteractions(holds);
    }

    private static CoinHoldEntity hold() {
        return CoinHoldEntity.create(new HoldOwner(ACCOUNT, "student-1", "course-1"),
                new HoldOrder(ORDER, HoldOrderType.DIRECT_PURCHASE, new BigDecimal("10.00")),
                Instant.now().plusSeconds(600), SystemActor.systemUserId());
    }
}
