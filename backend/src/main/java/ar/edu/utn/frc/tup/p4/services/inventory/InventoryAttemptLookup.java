package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.List;
import java.util.UUID;

/**
 * Reads the items of an attempt for other domains (challenges), without any
 * flag. Never locks and never writes (#519, ARQ-02).
 */
public interface InventoryAttemptLookup {

    /**
     * How many items are RESERVED for the attempt.
     * @param accountId account
     * @param attemptId Motor attempt id
     * @return the count
     */
    int countReserved(UUID accountId, String attemptId);

    /**
     * Items whose charge the closure of the attempt spent.
     * @param accountId account
     * @param attemptId Motor attempt id
     * @return the item ids, maybe none
     */
    List<UUID> findClosureSpentItemIds(UUID accountId, String attemptId);

    /**
     * Items whose charge a reversal of the attempt gave back.
     * @param accountId account
     * @param attemptId Motor attempt id
     * @return the item ids, maybe none
     */
    List<UUID> findRestoredItemIds(UUID accountId, String attemptId);
}
