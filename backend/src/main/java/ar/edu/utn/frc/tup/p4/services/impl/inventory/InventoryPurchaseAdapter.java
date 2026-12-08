package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldLookup;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryPurchasePort;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Reads the coin hold of an order to tell whether an item was paid. An order owns one hold
 * forever ({@code UNIQUE(account_id, order_id)}), so the lookup is exact. It only reads: the
 * hold transitions stay in the holds module.
 * <p>{@code app.inventory.equip.require-confirmed-purchase} is on unless it says otherwise.
 * Turned off, every purchase counts as confirmed: it is the switch to back the rule out if the
 * order of an item ever stops matching the order of its hold, and it is how the tests that
 * equip items without holds run.
 */
@SuppressWarnings("PMD.CommentSize")
@Component
public class InventoryPurchaseAdapter implements InventoryPurchasePort {

    /** Coin holds boundary of the holds module, read only. */
    private final CoinHoldLookup holds;
    /** Whether an unpaid item is kept from being equipped. */
    private final boolean requireConfirmedPurchase;

    /**
     * Builds the adapter.
     * @param coinHolds coin holds boundary, read only
     * @param required false to treat every purchase as confirmed
     */
    public InventoryPurchaseAdapter(
            CoinHoldLookup coinHolds,
            @Value("${app.inventory.equip.require-confirmed-purchase:true}") boolean required) {
        this.holds = coinHolds;
        this.requireConfirmedPurchase = required;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public PurchaseStatus statusOf(UUID accountId, String orderId) {
        if (!requireConfirmedPurchase) {
            return PurchaseStatus.CONFIRMED;
        }
        return holds.findHoldOfOrder(accountId, orderId)
                .map(InventoryPurchaseAdapter::toStatus)
                .orElse(PurchaseStatus.UNKNOWN);
    }

    private static PurchaseStatus toStatus(CoinHoldEntity hold) {
        return hold.getStatus() == HoldStatus.COMMITTED ? PurchaseStatus.CONFIRMED : PurchaseStatus.NOT_CONFIRMED;
    }
}
