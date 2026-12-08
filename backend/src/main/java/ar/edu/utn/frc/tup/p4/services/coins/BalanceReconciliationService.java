package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.dtos.coins.CohortReconciliationReport;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;

import java.util.UUID;

/**
 * Read-only diagnostic that compares totalBalance against the coins ledger.
 * Never corrects balance, ledger or holds: a detected mismatch is reported for
 * manual review, and any real correction still has to go through the
 * authorized reversal flow. Includes active and inactive accounts, and never
 * mixes cohorts or students together.
 */
public interface BalanceReconciliationService {

    /**
     * Locks the account, then compares its balance to the ledger sum.
     * @param accountId account to verify
     * @return diagnostic; a mismatch is reported, never thrown
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException
     *         when the account does not exist
     */
    AccountReconciliationResult reconcileAccount(UUID accountId);

    /**
     * Reconciles a cohort in batches; one failure never stops the rest.
     * @param courseCohortId external cohort identifier
     * @param batchSize accounts per lookup, 1 to 500; otherwise 400 INVALID_QUERY
     * @return aggregated results and failures for the whole cohort
     */
    CohortReconciliationReport reconcileCohort(String courseCohortId, int batchSize);

    /**
     * The ADMIN's on-demand report: reconcileCohort plus one audit line.
     * Only the ADMIN endpoint calls it; reconcileCohort audits nothing.
     * @param courseCohortId external cohort identifier
     * @param batchSize accounts per lookup, 1 to 500; otherwise 400 INVALID_QUERY
     * @return aggregated results and failures for the whole cohort
     */
    CohortReconciliationReport requestCohortReport(String courseCohortId, int batchSize);

    /**
     * Reconciles every account of every cohort, one short transaction each: the
     * scheduled job's run. One failure is inconclusive and never stops the rest.
     * @param batchSize accounts per lookup, 1 to 500; otherwise 400 INVALID_QUERY
     * @return counts of the run and the flagged accounts
     */
    CoinsReconciliationRunSummary reconcileAll(int batchSize);
}
