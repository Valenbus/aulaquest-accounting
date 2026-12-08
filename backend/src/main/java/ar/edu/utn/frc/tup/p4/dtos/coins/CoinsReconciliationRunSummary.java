package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Outcome of one full coins reconciliation run. Counts only: the detail of
 * each flagged account is already in its own log line.
 * @param checkedAccounts accounts visited, active and inactive
 * @param consistentAccounts accounts whose balance matches the ledger
 * @param discrepancyAccounts accounts whose balance differs from the ledger
 * @param inconclusiveAccounts accounts that could not be verified
 * @param flaggedAccountIds accounts with a discrepancy or no diagnostic
 * @param startedAt start of the run
 * @param finishedAt end of the run
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle requires one @param per component
public record CoinsReconciliationRunSummary(int checkedAccounts, int consistentAccounts, int discrepancyAccounts,
                                            int inconclusiveAccounts, List<UUID> flaggedAccountIds,
                                            Instant startedAt, Instant finishedAt) {

    /**
     * Defensive copy of the flagged accounts.
     * @param checkedAccounts accounts visited
     * @param consistentAccounts consistent accounts
     * @param discrepancyAccounts accounts with a discrepancy
     * @param inconclusiveAccounts inconclusive accounts
     * @param flaggedAccountIds accounts to review
     * @param startedAt start
     * @param finishedAt end
     */
    public CoinsReconciliationRunSummary {
        flaggedAccountIds = List.copyOf(flaggedAccountIds);
    }
}
