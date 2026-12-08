package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.UUID;

/**
 * Reads a life hold by primary key, in its own read-only transaction.
 * Built by LifeHoldsConfiguration.
 */
public class LifeHoldQueryServiceImpl implements LifeHoldQueryService {

    /** life_holds persistence. */
    private final LifeHoldRepository holds;

    /** Account access, to answer a hold of another organization like a missing one. */
    private final AccountAccessService accounts;

    /**
     * Wires the collaborators.
     * @param holdRepository life_holds persistence
     * @param accountAccess account access of the current organization
     */
    public LifeHoldQueryServiceImpl(LifeHoldRepository holdRepository, AccountAccessService accountAccess) {
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public LifeHoldStatusResponse getLifeHold(UUID lifeHoldId) {
        return holds.findById(lifeHoldId)
                .filter(hold -> accounts.isVisible(hold.getAccountId()))
                .map(LifeHoldQueryServiceImpl::toResponse)
                .orElseThrow(() -> new LifeHoldNotFoundException(lifeHoldId));
    }

    private static LifeHoldStatusResponse toResponse(LifeHoldEntity hold) {
        return new LifeHoldStatusResponse(hold.getId(), hold.getChallengeId(), hold.getStatus(),
                hold.getReleaseReason());
    }
}
