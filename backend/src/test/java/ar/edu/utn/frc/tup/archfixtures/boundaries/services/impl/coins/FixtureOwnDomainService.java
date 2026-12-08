package ar.edu.utn.frc.tup.archfixtures.boundaries.services.impl.coins;

import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.coins.FixtureLedgerRepository;
import ar.edu.utn.frc.tup.archfixtures.boundaries.repositories.messaging.FixtureIdempotencyRepository;

/** A coins service with its own repository and the messaging one: allowed. */
public class FixtureOwnDomainService {
    private final FixtureLedgerRepository ledger;
    private final FixtureIdempotencyRepository idempotency;

    public FixtureOwnDomainService(FixtureLedgerRepository ledger, FixtureIdempotencyRepository idempotency) {
        this.ledger = ledger;
        this.idempotency = idempotency;
    }

    public String entry() {
        return idempotency.register() + ledger.findEntry();
    }
}
