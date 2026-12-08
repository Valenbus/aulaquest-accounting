package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;

/**
 * One movement of a batch: the locked account and the entry that moves it.
 * @param account owner account, locked by the caller in this transaction
 * @param draft entry of that account, with the balance it leaves
 */
public record LedgerPosting(CoinsAccountHandle account, LedgerEntryDraft draft) {
}
