package ar.edu.utn.frc.tup.archfixtures.boundaries.services.impl.coins;

import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.coinholds.FixtureHoldRepository;

/** A coins service that reads the coinholds repository: what the rule forbids. */
public class FixtureCrossDomainService {
    private final FixtureHoldRepository holds;

    public FixtureCrossDomainService(FixtureHoldRepository holds) {
        this.holds = holds;
    }

    public String hold() {
        return holds.findHold();
    }
}
