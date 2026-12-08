package ar.edu.utn.frc.tup.p4.services.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;

import java.util.UUID;

/**
 * Read side of life holds. A contingency for Motor when it suspects an event
 * was lost; the events stay the normal channel.
 */
public interface LifeHoldQueryService {

    /**
     * Reads the current state of one hold, without locking it.
     * @param lifeHoldId hold identifier
     * @return its state, challenge and release reason
     * @throws ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException
     *         when no hold has that identifier
     */
    LifeHoldStatusResponse getLifeHold(UUID lifeHoldId);
}
