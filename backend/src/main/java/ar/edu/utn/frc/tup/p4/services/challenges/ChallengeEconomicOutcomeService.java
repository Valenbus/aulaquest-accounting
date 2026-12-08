package ar.edu.utn.frc.tup.p4.services.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;

/** Read use case for the economic outcome of one challenge attempt. */
public interface ChallengeEconomicOutcomeService {

    /**
     * Reads lives, coins and items of the attempt in one consistent read, then the
     * PAR-12 maximum from Courses with no transaction open.
     * @param key student and course cohort key
     * @param attemptId challenge attempt identifier
     * @return the economic outcome
     */
    ChallengeEconomicOutcomeResponse getAttemptEconomicOutcome(AccountKey key, String attemptId);
}
