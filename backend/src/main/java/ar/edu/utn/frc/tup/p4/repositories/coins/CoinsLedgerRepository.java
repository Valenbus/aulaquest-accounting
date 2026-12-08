package ar.edu.utn.frc.tup.p4.repositories.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * Coins-owned persistence boundary for the append-only ledger.
 * Intentionally exposes no update and no delete operation: a coins entry
 * is never mutated and never removed, and a save-through-merge path must
 * not exist. Insertions happen inside the caller writable transaction.
 */
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: findAccountPage @param tags exceed 6 lines
public interface CoinsLedgerRepository {

    /**
     * Inserts a newly created entry without committing.
     * @param entry validated transient entry to persist
     * @throws IllegalStateException when there is no active writable transaction
     */
    void insert(CoinsLedgerEntryEntity entry);

    /**
     * Reads an entry by its primary key, including reversals.
     * @param id entry identifier
     * @return existing entry, or empty when absent
     */
    Optional<CoinsLedgerEntryEntity> findById(UUID id);

    /**
     * Finds the compensating entry of an original one, if it exists, with a locking
     * read that sees the latest committed rows instead of the transaction snapshot.
     * @param originalId original entry identifier
     * @return the reversal entry, or empty when the original was not reversed
     * @throws IllegalStateException when there is no active writable transaction
     */
    Optional<CoinsLedgerEntryEntity> findByReversionOfIdForUpdate(UUID originalId);

    /**
     * Returns one page of an account history, newest first.
     * @param accountId owner account
     * @param from inclusive lower bound of the time window, null to skip
     * @param to exclusive upper bound of the time window, null to skip
     * @param page zero-based page number
     * @param size page size, greater than zero
     * @return page rows with the reversal relationship already resolved
     */
    List<LedgerEntryView> findAccountPage(UUID accountId, Instant from, Instant to, int page, int size);

    /**
     * Counts the rows the same filters would return.
     * @param accountId owner account
     * @param from inclusive lower bound of the time window, null to skip
     * @param to exclusive upper bound of the time window, null to skip
     * @return number of matching rows
     * @throws IllegalArgumentException on an inverted window
     */
    long countAccountEntries(UUID accountId, Instant from, Instant to);

    /**
     * Sums every amount of an account, including original entries and their reversals.
     * @param accountId owner account
     * @return exact sum of signed amounts, zero when the account has no entries
     */
    BigDecimal sumAmountByAccount(UUID accountId);

    /**
     * The same sum as {@link #sumAmountByAccount} for a batch of accounts, in one query (#528).
     * @param accountIds owner accounts
     * @return exact sum of signed amounts per account; an account without entries is absent
     */
    Map<UUID, BigDecimal> sumAmountByAccounts(Collection<UUID> accountIds);

    /**
     * Tells whether an attempt already credited coins to an account, as the credit or as its bonus.
     * The real guarantee is the unique index, this read only avoids the violation.
     * @param accountId owner account
     * @param challengeId attempt identifier stored as the source reference
     * @return true when a CHALLENGE_CREDIT or CHALLENGE_BONUS_CREDIT entry exists for that account and attempt
     */
    boolean existsChallengeCredit(UUID accountId, String challengeId);

    /**
     * Finds the reward of a chest attempt in any account of any organization. There is at most
     * one: the unique index on the source reference of a CHEST_REWARD_CREDIT.
     * @param attemptId chest attempt stored as the source reference
     * @return the entry, or empty when the attempt credited nothing
     */
    Optional<CoinsLedgerEntryEntity> findChestReward(String attemptId);

    /**
     * Finds the entries that credited coins to an attempt in an account: its CHALLENGE_CREDIT, if
     * any, and every adjustment of a rectification. Reversals are not included.
     * @param accountId owner account
     * @param challengeId attempt identifier stored as the source reference
     * @return the entries, oldest first; empty when the attempt credited nothing
     */
    List<CoinsLedgerEntryEntity> findChallengeAcreditations(UUID accountId, String challengeId);

    /**
     * Net coins of an attempt: its credit and adjustments, plus the reversals of those entries.
     * @param accountId owner account
     * @param challengeId attempt identifier stored as the source reference
     * @return the signed sum, zero when the attempt moved nothing
     */
    BigDecimal sumChallengeNetAmount(UUID accountId, String challengeId);

    /**
     * Tells whether any credit or adjustment of an attempt has a COINS_REVERSAL.
     * @param accountId owner account
     * @param challengeId attempt identifier stored as the source reference
     * @return true if at least one entry of the attempt was reversed
     */
    boolean existsChallengeReversal(UUID accountId, String challengeId);

    /**
     * Movement types of the entries of an account that reference one source. Read only: the
     * collective batch uses it to learn how a goal was charged (COLLECTIVE_PURCHASE_DEBIT or
     * COLLECTIVE_FORFEIT_DEBIT), because the hold does not keep the settlement.
     * @param accountId owner account
     * @param sourceReferenceId source stored in the entry, such as the order of a goal
     * @return the movement types, empty when no entry references that source
     */
    List<CoinMovementType> findMovementTypesByReference(UUID accountId, String sourceReferenceId);

    /**
     * Entries that the confirmation of an order left in an account, whatever their debit type, so
     * the purchase refund (#435) can tell a refundable purchase from anything else. Reversals are
     * left out: they copy the source reference of the entry they compensate.
     * @param accountId owner account
     * @param orderId order of the hold, stored as the source reference of its debit
     * @return the entries, oldest first; empty when the order debited nothing
     */
    List<CoinsLedgerEntryEntity> findOrderEntries(UUID accountId, String orderId);
}
