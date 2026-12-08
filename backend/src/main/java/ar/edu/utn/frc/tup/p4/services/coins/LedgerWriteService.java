package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Append-only coins writer. All methods join the caller's existing transaction
 * and never open or commit an independent one; invoked without a writable
 * transaction they fail explicitly. The transaction-enforcement boundary is the
 * repository and the account/outbox implementations (MANDATORY semantics).
 */
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: appendDebitEntry @param tags exceed 6
public interface LedgerWriteService {

    /**
     * Inserts a validated entry and writes its accounting event to the outbox
     * in the same transaction. The only persistence path of the coins module.
     * @param draft fully specified entry to validate and persist
     * @return the persisted entry
     */
    CoinsLedgerEntryEntity recordEntry(LedgerEntryDraft draft);

    /**
     * Posts a movement: writes the entry and moves the balance by its amount, always in that
     * order and in the caller's transaction, so the two never diverge (COIN-09, #517). The draft's
     * balanceAfter must be the locked balance plus its amount, and a debit cannot leave the total
     * below what holds reserved; either one is a broken invariant, logged as critical and stopped
     * before anything is written.
     * @param account owner account, locked by the caller in this transaction
     * @param draft entry of that account, with the balance it leaves
     * @return the persisted entry
     * @throws IllegalArgumentException when the entry belongs to another account
     * @throws IllegalStateException when balanceAfter does not match, or a debit would uncover the
     *         reserved balance
     */
    CoinsLedgerEntryEntity post(CoinsAccountHandle account, LedgerEntryDraft draft);

    /**
     * Same as {@link #post} for a batch of accounts, with one save for every
     * balance (#520, COIN-02): each post would flush its account, and a flush
     * walks the whole persistence context. Every draft is checked before the
     * first entry, so a mismatch writes nothing.
     * @param postings one movement per account, each account locked by the
     *        caller in this transaction; an account appears only once
     * @return the persisted entries, in the order of the postings
     * @throws IllegalArgumentException when an account appears twice, or an
     *         entry belongs to another account
     * @throws IllegalStateException as {@link #post}, for any of the drafts
     */
    List<CoinsLedgerEntryEntity> postAll(List<LedgerPosting> postings);

    /**
     * Posts the compensating entries of one attempt on one account (#517).
     * The reservations are a rule of the net, not of each step (#552): one
     * entry may pass below what holds reserved if the next one brings the
     * balance back. So the balanceAfter chain is checked for every draft,
     * then the entries are written and the balance moves once, by the net.
     * A net debit that uncovers the reserved balance stops before writing.
     * @param account owner account, locked by the caller in this transaction
     * @param drafts COINS_REVERSAL entries of that account, in order; each
     *        balanceAfter follows the previous one
     * @return the persisted entries, in the order of the drafts
     * @throws IllegalArgumentException when there are no drafts, one is not a
     *         reversal, or belongs to another account
     * @throws IllegalStateException when the chain does not match, or the net
     *         debit would uncover the reserved balance
     */
    List<CoinsLedgerEntryEntity> postReversal(CoinsAccountHandle account, List<LedgerEntryDraft> drafts);

    /**
     * Records a debit whose balance Persona 4 already deducted; never deducts
     * again nor touches reservedBalance.
     * @param accountId owner account, locked by the caller in this transaction
     * @param amountMagnitude positive debit magnitude
     * @param type any {@link CoinDebitType}
     * @param orderId business reference of the confirmed hold
     * @param description optional note
     * @return the persisted debit entry
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coins.NegativeBalanceDebitException
     *         when the already-deducted balance is negative
     */
    CoinsLedgerEntryEntity appendDebitEntry(UUID accountId, BigDecimal amountMagnitude, CoinDebitType type,
                                            String orderId, String description);
}
