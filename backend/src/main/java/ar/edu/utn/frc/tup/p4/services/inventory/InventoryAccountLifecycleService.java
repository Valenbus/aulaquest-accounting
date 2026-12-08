package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.UUID;

/**
 * What happens to the items of an account when it is unenrolled, archived or
 * enrolled again. It needs only the inventory repository, so it does not
 * depend on any inventory flag, on the account port or on the outbox: an
 * unenrolled student's items must be normalized even when the rest of the
 * inventory module is switched off. Every method joins the caller's
 * transaction, in which the account is already locked; none opens its own.
 */
public interface InventoryAccountLifecycleService {

    /**
     * Deactivates the inventory of an account on unenrollment or archiving.
     * EQUIPPED and RESERVED items return to AVAILABLE and every record of the
     * account is marked inactive. Charges and CONSUMED items are preserved,
     * and no ledger entry or event is written. Repeating it changes nothing.
     * The caller already holds the account lock; it is not taken again.
     * @param accountId account being deactivated, never null
     */
    void deactivateInventoryForAccount(UUID accountId);

    /**
     * Reactivates the inventory of an account on re-enrollment. It only
     * reverts the inactive mark: no charge is restored, no CONSUMED item is
     * resurrected and nothing is equipped again.
     * @param accountId account being reactivated, never null
     */
    void reactivateInventoryForAccount(UUID accountId);
}
