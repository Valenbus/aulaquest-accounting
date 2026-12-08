package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Coins reversal: the administrative one, requested by BackOffice on behalf of an ADMIN, the one
 * of a settled attempt and the refund of a purchase that Market could not deliver.
 * Joins the caller's existing transaction (MANDATORY-style, like
 * {@link LedgerWriteService}) and never opens or commits one of its own; in the
 * real flow, {@code CoinReversalRequestHandler} owns that transaction, since it
 * also has to register idempotency and save the response in the same unit of
 * work. This service only knows how to reverse one entry exactly once.
 */
@SuppressWarnings("PMD.CommentSize") // file-wide in PMD 7: reverseTransaction @param tags exceed 6
public interface LedgerReversalService {

    /**
     * Reverses one original entry with a new compensating COINS_REVERSAL entry.
     * The balance may go negative, but never below a positive reservedBalance.
     * Rejects with the typed exceptions of {@code exceptions.coins}, plus
     * {@code AccountInactiveException} / {@code AccountNotFoundException}.
     * @param ledgerEntryId original entry to reverse
     * @param actorId administrator requesting the reversal
     * @param actorRole role of the requesting actor; only ADMIN is authorized
     * @param reason mandatory, non-blank audit reason
     * @param expectedAmount optional magnitude to match the original's absolute
     *                       amount; null skips the check
     * @return the persisted compensating entry, never the original
     */
    CoinsLedgerEntryEntity reverseTransaction(UUID ledgerEntryId, UUID actorId, ActorRole actorRole,
                                              String reason, BigDecimal expectedAmount);

    /**
     * Same reversal, for the void of a manual grant: it also accepts a PROFESSOR, because the
     * professor who made a grant may void it. Who may void which grant is checked by the caller;
     * that the entry is a manual grant, here.
     * @param ledgerEntryId the MANUAL_GRANT_* entry to reverse
     * @param actorId person voiding it
     * @param actorRole ADMIN or PROFESSOR
     * @param reason mandatory, non-blank audit reason
     * @return the persisted compensating entry
     * @throws IllegalArgumentException if the entry is not a MANUAL_GRANT_*: nothing is written
     */
    CoinsLedgerEntryEntity reverseManualGrant(UUID ledgerEntryId, UUID actorId, ActorRole actorRole, String reason);

    /**
     * Reverses every entry given, which are the credit and the adjustments of one settled
     * attempt, with one compensating COINS_REVERSAL each (reversion_of_id is unique). The
     * reservations are checked once, against the net of all of them and before the first
     * entry is written, so it is all or nothing. The balance may go negative, but never
     * below a positive reservedBalance.
     * @param ledgerEntryIds entries to reverse, all of one account, at least one
     * @param actorId administrator or professor requesting the reversal
     * @param actorRole role of the requesting actor; ADMIN or PROFESSOR are authorized
     * @param reason mandatory, non-blank audit reason
     * @return the persisted compensating entries, in the order of the originals
     */
    List<CoinsLedgerEntryEntity> reverseChallengeTransactions(List<UUID> ledgerEntryIds, UUID actorId,
                                                              ActorRole actorRole, String reason);

    /**
     * Refunds a purchase that Market confirmed and could not deliver (#435): one COINS_REVERSAL of
     * a DIRECT_PURCHASE_DEBIT or AUCTION_WIN_DEBIT, by the full amount, with the SERVICE role and
     * the fixed id of SystemActor, because nobody is behind it. The caller already checked the
     * hold and the amount; this method only knows how to reverse that one debit exactly once.
     * The account must be active: provisional rule, to confirm with the PO.
     * @param ledgerEntryId debit to reverse
     * @param producer service that asked, for the audit line
     * @param reason mandatory, non-blank audit reason of up to 100 characters
     * @return the persisted compensating entry
     */
    CoinsLedgerEntryEntity reversePurchaseDebit(UUID ledgerEntryId, String producer, String reason);

    /**
     * Finds the entries that the confirmation of an order left in an account, reversals excluded.
     * @param accountId owner account
     * @param orderId order of the hold
     * @return the entries, oldest first; empty when the order debited nothing
     */
    List<CoinsLedgerEntryEntity> findOrderEntries(UUID accountId, String orderId);

    /**
     * Finds the entry that compensates another one, with a locking read.
     * @param originalId entry that may have been reversed
     * @return the COINS_REVERSAL entry, or empty when it was never reversed
     */
    Optional<CoinsLedgerEntryEntity> findReversalOf(UUID originalId);

    /**
     * Finds the entries that credited coins to an attempt: its CHALLENGE_CREDIT, if any, and the
     * adjustments of its rectifications. Reversals are not included.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the entries, oldest first; empty if the attempt credited nothing
     */
    List<CoinsLedgerEntryEntity> findChallengeAcreditations(UUID accountId, String challengeId);

    /**
     * Tells whether any of the entries already has a compensating entry, with a locking read.
     * @param entries entries to check
     * @return true if at least one was reversed
     */
    boolean anyReversed(List<CoinsLedgerEntryEntity> entries);
}
