package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class LifeHoldLookupImpl implements LifeHoldLookup {

    /** Its repository. */
    private final LifeHoldRepository holds;

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> findOfAttempt(UUID accountId, String attemptId) {
        return holds.findByAccountAndChallenge(accountId, attemptId);
    }
}
