package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeEconomicOutcomeResponse;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.challenges.ChallengeEconomicOutcomeService;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;

/**
 * Default {@link ChallengeEconomicOutcomeService}. It opens no transaction:
 * the reader commits its read first and only then is Courses asked for
 * PAR-12, so no connection is held while another service answers.
 */
@Service
@RequiredArgsConstructor
public class ChallengeEconomicOutcomeServiceImpl implements ChallengeEconomicOutcomeService {

    /** Technical log of the service. */
    private static final Logger LOGGER = LoggerFactory.getLogger(ChallengeEconomicOutcomeServiceImpl.class);

    /** consistent read, in its own transaction. */
    private final ChallengeEconomicOutcomeReader reader;
    /** PAR-12 of the cohort. */
    private final LifeParametersProvider lifeParameters;

    /** {@inheritDoc} */
    @Override
    // Without a transaction: the read below closes its own before Courses is called.
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public ChallengeEconomicOutcomeResponse getAttemptEconomicOutcome(AccountKey key, String attemptId) {
        Objects.requireNonNull(key, "key is required");
        ChallengeEconomicOutcomeResponse response = reader.read(key, attemptId);
        return response.withMaxLives(maxLives(key.courseCohortId()));
    }

    // Courses down must not hide the attempt effect: the maximum is unknown.
    private Integer maxLives(String courseCohortId) {
        try {
            return lifeParameters.forCohort(courseCohortId).maxLives();
        } catch (LifeParametersUnavailableException exception) {
            // The provider already logged the WARN with the cause.
            LOGGER.debug("PAR-12 unavailable; max_lives goes out as null");
            return null;
        }
    }
}
