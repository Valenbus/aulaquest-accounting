package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.UUID;

/**
 * Ends the time based items that nobody reserved (tpi-accounting#447).
 * The caller opens the transaction: one item each, in READ COMMITTED.
 */
public interface InventoryExpirationService {

    /**
     * Moves a time based item to CONSUMED if it is still AVAILABLE or
     * EQUIPPED and has ended. Locks the account first and revalidates the
     * item under that lock. An inactive account does not stop it.
     * @param itemId item that the job listed
     * @return true if it expired now; false if another flow reserved,
     *         revoked or consumed it first
     */
    boolean expireItem(UUID itemId);
}
