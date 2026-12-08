package ar.edu.utn.frc.tup.p4.services.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads the life hold of an attempt for other domains (challenges), without any
 * flag. Never locks and never writes (#519, ARQ-02).
 */
public interface LifeHoldLookup {

    /**
     * The life hold of the attempt, in any status.
     * @param accountId account
     * @param attemptId Motor attempt id
     * @return the hold, if there was one
     */
    Optional<LifeHoldEntity> findOfAttempt(UUID accountId, String attemptId);
}
