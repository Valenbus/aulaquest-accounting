package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;

import java.util.List;
import java.util.UUID;

/**
 * Reads the lives ledger of an attempt for other domains (challenges), without
 * any flag. What each movement type means is in LifeMovementType (#519,
 * ARQ-02).
 */
public interface LivesLedgerLookup {

    /**
     * Every lives entry of the attempt.
     * @param accountId account
     * @param attemptId Motor attempt id
     * @return the entries, maybe none
     */
    List<LivesLedgerEntryEntity> findAttemptEntries(UUID accountId, String attemptId);
}
