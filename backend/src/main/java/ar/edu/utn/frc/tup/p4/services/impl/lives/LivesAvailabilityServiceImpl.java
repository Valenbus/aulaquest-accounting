package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.lives.LivesAvailabilityService;
import java.util.Objects;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Lives availability for the Roadmap gate: one read of the account through
 * person 1's port, with no lock. It never asks Courses, on purpose: the gate
 * sits in the hot path of starting a challenge and a Courses outage must not
 * block challenges. An inactive account answers like any other, with the
 * values the deactivation left. Details in accounting-modelo.md, "Endpoints
 * para Roadmap".
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.lives.availability.enabled", havingValue = "true", matchIfMissing = false)
public class LivesAvailabilityServiceImpl implements LivesAvailabilityService {

    /** Account access of person 1; the only way into the account from here. */
    private final AccountAccessService accounts;

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public LivesAvailabilityResponse getAvailability(AccountKey key) {
        Objects.requireNonNull(key, "key");
        StudentAccount account = accounts.findByKey(key);
        return new LivesAvailabilityResponse(account.getCurrentLives(), account.getReservedLives());
    }
}
