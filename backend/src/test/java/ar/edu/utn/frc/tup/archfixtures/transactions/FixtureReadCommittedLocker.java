package ar.edu.utn.frc.tup.archfixtures.transactions;

import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Bloquea en READ COMMITTED, se une a la transaccion de otro o solo lee: cumple la regla. */
public class FixtureReadCommittedLocker {

    private final FixtureLockPort port = new FixtureLockPort();

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public String run(String id) {
        return port.lockById(id);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public String joinTheCaller(String id) {
        return port.lockById(id);
    }

    @Transactional
    public String withoutLock(String id) {
        return id;
    }
}
