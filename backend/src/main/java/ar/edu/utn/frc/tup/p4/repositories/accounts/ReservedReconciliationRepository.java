package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.ReservedSnapshot;
import java.util.List;

/**
 * Read-only queries of the reserved diagnostic (#511, OBS-02). Each one is a
 * single statement over every organization, so InnoDB answers it from one
 * snapshot: a hold and its reserved counter change in the same transaction,
 * and one statement sees both or neither. Never locks, never writes.
 */
public interface ReservedReconciliationRepository {

    /**
     * Accounts whose reserved_balance differs from the sum of their PENDING
     * coin holds, or is positive and above total_balance.
     * @param limit maximum rows to return
     * @return the accounts, by id
     */
    List<ReservedSnapshot> findCoinDiscrepancies(int limit);

    /**
     * Accounts whose reserved_lives differs from their PENDING life holds.
     * @param limit maximum rows to return
     * @return the accounts, by id
     */
    List<ReservedSnapshot> findLifeDiscrepancies(int limit);
}
