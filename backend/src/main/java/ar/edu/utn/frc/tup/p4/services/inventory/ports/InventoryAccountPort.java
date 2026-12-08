package ar.edu.utn.frc.tup.p4.services.inventory.ports;

import java.util.Optional;
import java.util.UUID;

/**
 * Account access boundary used by inventory services, mirroring Persona 1's
 * {@code AccountAccessService}. Lock implementations require an existing
 * writable transaction and never open an independent one. Missing accounts
 * throw the common exceptions.accounts.AccountNotFoundException.
 */
public interface InventoryAccountPort {

    /**
     * Reads an account, including inactive state, without a write lock.
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @return the account handle, or empty when the pair has no account
     */
    Optional<InventoryAccountHandle> findOptionalByKey(String studentId, String courseCohortId);

    /**
     * Locks only the requested account in the caller's transaction.
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @return account handle managed by this transaction
     */
    InventoryAccountHandle lockByKey(String studentId, String courseCohortId);

    /**
     * Reads an account by its internal identifier, without a write lock. Needed
     * to resolve studentId/courseCohortId when a caller only has accountId.
     * A miss never marks the caller's transaction rollback-only.
     * @param accountId internal account identifier
     * @return the account handle, or empty when unknown
     */
    Optional<InventoryAccountHandle> findByAccountId(UUID accountId);
}
