package ar.edu.utn.frc.tup.p4.repositories.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Inventory persistence boundary; intentionally has no delete or merge operation. */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
public interface InventoryItemRepository {
    /**
     * Reads one instance by primary key without locking.
     * @param id instance primary key
     * @return existing instance, including inactive ones
     */
    Optional<InventoryItemEntity> findById(UUID id);

    /**
     * Reads all instances of one account, in any state.
     * @param accountId account identifier
     * @return instances ordered by primary key
     */
    List<InventoryItemEntity> findByAccountId(UUID accountId);

    /**
     * Locks the instance an order already credited to an account, if any.
     * @param accountId owning account
     * @param orderId Mercado order the instance comes from
     * @return the instance, or empty when the order was never credited
     */
    Optional<InventoryItemEntity> lockByAccountIdAndOrderId(UUID accountId, String orderId);

    /**
     * Reads the reserved instances of one account for one challenge.
     * @param accountId account identifier
     * @param challengeId challenge identifier
     * @param status expected reserved state
     * @return reserved instances ordered by primary key
     */
    List<InventoryItemEntity> findByAccountIdAndReservedChallengeIdAndStatus(
            UUID accountId, String challengeId, ItemStatus status);

    /**
     * Reads the instances of one account in any of the given states.
     * @param accountId account identifier
     * @param statuses states to include
     * @return matching instances ordered by primary key
     */
    List<InventoryItemEntity> findByAccountIdAndStatusIn(UUID accountId, Collection<ItemStatus> statuses);

    /**
     * Lists the time based instances that ended and nobody has reserved: AVAILABLE or
     * EQUIPPED, with an end not after the instant, also inactive ones (INV-01: the
     * unenrollment marks them so, and they expire all the same). It spans every organization and
     * locks nothing; each one is revalidated under the lock of its account.
     * @param now instant to compare the end with
     * @param limit most ids to return, at least 1
     * @return ids ordered by end and then id, so a failed one cannot hide the rest forever
     */
    List<UUID> findExpiredIds(Instant now, int limit);

    /**
     * Locks one instance for a transition.
     * @param id instance primary key
     * @return freshly locked instance in the current writable transaction
     */
    Optional<InventoryItemEntity> lockById(UUID id);

    /**
     * Locks the reserved instances of one account for one challenge.
     * @param accountId account identifier
     * @param challengeId challenge identifier
     * @param status expected reserved state
     * @return freshly locked reserved instances in the current writable transaction
     */
    List<InventoryItemEntity> lockByAccountIdAndReservedChallengeIdAndStatus(
            UUID accountId, String challengeId, ItemStatus status);

    /**
     * Locks every instance of one account, in any state, for an account-wide
     * change.
     * @param accountId account identifier
     * @return freshly locked instances ordered by primary key, so concurrent
     *         callers lock in the same order
     */
    List<InventoryItemEntity> lockByAccountId(UUID accountId);

    /**
     * Persists a newly constructed transient instance, never a detached merge.
     * @param item instance to insert
     */
    void insert(InventoryItemEntity item);

    /**
     * Reads the minimal projection needed by account inventory queries.
     * @param accountId account identifier
     * @return item views in any state but REVOKED, newest first, ties broken by id
     */
    List<InventoryItemView> findViewsByAccountId(UUID accountId);

    /**
     * Same projection as {@link #findViewsByAccountId(UUID)}, only for the
     * given states. REVOKED is never listed, even when asked for.
     * @param accountId account identifier
     * @param statuses states to list; must not be empty
     * @return item views in those states, newest first, ties broken by id
     */
    List<InventoryItemView> findViewsByAccountId(UUID accountId, Collection<ItemStatus> statuses);

    /**
     * Reads one page of the item history of an account, in any state and
     * whether the record is active or not. The order is fixed: newest first.
     * @param accountId account identifier
     * @param page zero-based page number, not negative
     * @param size rows per page, at least 1
     * @return the page and the size of the whole history
     */
    InventoryHistoryPage findHistoryByAccountId(UUID accountId, int page, int size);

    /**
     * Reads one page of the item ledger of an account: purchases, spent and
     * returned charges, and revocations. Reservations, releases and closures
     * that spent nothing are left out. Newest first, ties broken by id.
     * @param accountId account identifier
     * @param from inclusive lower bound, or null
     * @param to exclusive upper bound, or null
     * @param page zero-based page number, not negative
     * @param size rows per page, at least 1
     * @return the movements of the page
     */
    List<ItemMovementEntryResponse> findMovements(UUID accountId, Instant from, Instant to, int page, int size);

    /**
     * Counts the movements {@link #findMovements} would page through.
     * @param accountId account identifier
     * @param from inclusive lower bound, or null
     * @param to exclusive upper bound, or null
     * @return how many movements match
     */
    long countMovements(UUID accountId, Instant from, Instant to);
}
