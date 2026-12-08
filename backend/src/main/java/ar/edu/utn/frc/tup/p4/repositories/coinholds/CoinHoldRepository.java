package ar.edu.utn.frc.tup.p4.repositories.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Coin-holds persistence boundary for the coin_holds table.
 * Intentionally exposes no delete, save or merge: a hold is never removed,
 * and its transitions are flushed from a locked, managed entity.
 */
public interface CoinHoldRepository {

    /**
     * Inserts a newly created hold without committing.
     * @param hold validated transient hold to persist
     * @throws IllegalStateException when there is no writable transaction
     */
    void insert(CoinHoldEntity hold);

    /**
     * Reads a hold by its primary key, in any status, without locking.
     * @param id hold identifier
     * @return existing hold, or empty when absent
     */
    Optional<CoinHoldEntity> findById(UUID id);

    /**
     * Locks one hold; the caller must have locked its account first.
     * @param id hold identifier
     * @return freshly locked hold in the current writable transaction
     * @throws IllegalStateException when there is no writable transaction
     */
    Optional<CoinHoldEntity> lockById(UUID id);

    /**
     * Reads the single hold of an order, in any status.
     * An order owns one hold forever.
     * @param accountId owner account
     * @param orderId external Market order
     * @return existing hold, or empty when the order never had one
     */
    Optional<CoinHoldEntity> findByAccountAndOrder(UUID accountId, String orderId);

    /**
     * Reads the PENDING holds of an account, soonest expiration first.
     * @param accountId owner account
     * @return pending holds, empty when there is none
     */
    List<CoinHoldEntity> findPendingByAccount(UUID accountId);

    /**
     * Reads, without locking, the PENDING holds of an order in one course,
     * across every account, ordered by account and then by identifier:
     * the order in which the locks are taken.
     * @param courseId course of the order
     * @param orderId external Market order
     * @return pending holds, empty when there is none
     */
    List<CoinHoldEntity> findPendingByCourseOrder(String courseId, String orderId);

    /**
     * Reads, without locking, the COMMITTED holds of an order in one
     * course, every account. COMMITTED is terminal; sort them yourself.
     * @param courseId course of the order
     * @param orderId external Market order
     * @return committed holds, empty when there is none
     */
    List<CoinHoldEntity> findCommittedByCourseOrder(String courseId, String orderId);

    /**
     * Locks every PENDING hold of an account already locked by the caller.
     * @param accountId owner account
     * @return freshly locked pending holds, in identifier order
     * @throws IllegalStateException when there is no writable transaction
     */
    List<CoinHoldEntity> lockPendingByAccount(UUID accountId);

    /**
     * Reads the PENDING holds of an order across every account, without locking.
     * @param orderId external Market order
     * @return pending hold identifiers, in identifier order
     */
    List<UUID> findPendingIdsByOrder(String orderId);

    /**
     * Reads a bounded batch of PENDING holds whose expiration already passed.
     * @param now reference instant; holds expiring strictly before it qualify
     * @param limit maximum rows, greater than zero
     * @return hold identifiers, oldest expiration first
     */
    List<UUID> findExpiredPendingIds(Instant now, int limit);

    /**
     * Lists the organizations that own at least one account, whose hold lifetimes
     * Backoffice may set apart from the global ones.
     * @return organization identifiers, in identifier order
     */
    List<String> findOrganizationsWithAccounts();
}
