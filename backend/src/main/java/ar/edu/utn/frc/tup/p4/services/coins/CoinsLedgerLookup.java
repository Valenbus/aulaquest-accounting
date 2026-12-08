package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.shared.TransactionPhase;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinDebitType;

import java.util.Set;
import java.util.UUID;

/**
 * Reads the coins ledger for other domains (coin holds), without any flag.
 * Never writes (#519, ARQ-02).
 */
public interface CoinsLedgerLookup {

    /**
     * Whether the account has a debit of that type for the reference (an order
     * id).
     * @param accountId account
     * @param reference source reference of the entry
     * @param debitType debit type
     * @return true when there is one
     */
    boolean hasDebit(UUID accountId, String reference, CoinDebitType debitType);

    /**
     * Phases of the coins entries of a reference (an attempt id): FIX for a
     * rectification, UNDO for a reversal. Each movement type states its phase,
     * so a new type is classified where it is added.
     * @param accountId account
     * @param reference source reference of the entries
     * @return the phases present, empty when there is no entry
     */
    Set<TransactionPhase> phasesOf(UUID accountId, String reference);
}
