package ar.edu.utn.frc.tup.p4.services.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;

/** The light lives read the Roadmap gate uses before a student starts a challenge. */
public interface LivesAvailabilityService {

    /**
     * Reads the current and reserved lives of one account, as they are stored.
     * @param key student/cohort pair, always both
     * @return the two values, never recalculated here
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when there is no account for that pair
     */
    LivesAvailabilityResponse getAvailability(AccountKey key);
}
