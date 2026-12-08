package ar.edu.utn.frc.tup.archfixtures.api;

import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Un controller que se saltea el servicio y usa un repositorio. */
@RestController
@RequestMapping("${app.api.private-path}/fixtures")
public class FixtureRepositoryController {

    private final CoinsLedgerRepository ledger;

    public FixtureRepositoryController(CoinsLedgerRepository ledger) {
        this.ledger = ledger;
    }

    public CoinsLedgerRepository ledger() {
        return ledger;
    }
}
