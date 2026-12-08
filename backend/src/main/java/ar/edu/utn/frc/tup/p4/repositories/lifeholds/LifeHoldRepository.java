package ar.edu.utn.frc.tup.p4.repositories.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Persistence boundary of life_holds, owned by persona 6.
 * No delete: a hold is never removed, it only transitions in place.
 * Lock methods need a write transaction; lock the account first.
 */
public interface LifeHoldRepository {

    /**
     * Inserts a new hold and flushes so constraint violations surface here.
     * @param hold transient hold built by LifeHoldEntity.open
     */
    void insert(LifeHoldEntity hold);

    /**
     * Reads a hold without locking.
     * @param lifeHoldId hold identifier
     * @return the hold, or empty when absent
     */
    Optional<LifeHoldEntity> findById(UUID lifeHoldId);

    /**
     * Reads the hold of an account for a challenge, without locking.
     * @param accountId owner account
     * @param challengeId challenge identifier
     * @return the hold in any state, or empty when none was ever created
     */
    Optional<LifeHoldEntity> findByAccountAndChallenge(UUID accountId, String challengeId);

    /**
     * Locks a hold by id (SELECT ... FOR UPDATE).
     * @param lifeHoldId hold identifier
     * @return the locked hold, or empty when absent
     */
    Optional<LifeHoldEntity> lockById(UUID lifeHoldId);

    /**
     * Locks the hold of an account for a challenge.
     * Callers run in READ COMMITTED: the read before the lock sets the snapshot.
     * @param accountId owner account, already locked by the caller
     * @param challengeId challenge identifier
     * @return the locked hold in any state, or empty when none exists
     */
    Optional<LifeHoldEntity> lockByAccountAndChallenge(UUID accountId, String challengeId);

    /**
     * Locks every PENDING hold of one account, in a stable order.
     * Callers run in READ COMMITTED: the read before the lock sets the snapshot.
     * @param accountId owner account, already locked by the caller
     * @return locked PENDING holds; empty when there are none
     */
    List<LifeHoldEntity> lockPendingByAccount(UUID accountId);
}
