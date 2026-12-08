package ar.edu.utn.frc.tup.archfixtures.transactions;

import org.springframework.transaction.annotation.Transactional;

/** Abre una transaccion sin fijar el aislamiento y bloquea: queda en REPEATABLE READ. */
public class FixtureDefaultIsolationLocker {

    private final FixtureLockPort port = new FixtureLockPort();

    @Transactional
    public String run(String id) {
        return port.lockById(id);
    }
}
