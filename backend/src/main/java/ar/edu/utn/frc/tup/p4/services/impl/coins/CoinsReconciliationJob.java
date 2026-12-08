package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinsReconciliationRunSummary;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Coins reconciliation job (G12-HU04a, same scheme as the lives one, team
 * decision 2026-09-27): reconciles every account of every cohort off-peak.
 * Diagnostic only: each flagged account gets its own log line and nothing is
 * ever corrected. MessagingSchedulingConfig enables the scheduler; this job
 * also needs both of its flags, so it never starts without the service.
 */
@Component
@Slf4j
@ConditionalOnProperty(name = {"app.coins.reconciliation.enabled", "app.coins.reconciliation.job-enabled"},
        havingValue = "true", matchIfMissing = false)
public class CoinsReconciliationJob {

    /** MDC key of the log pattern, the same one TraceCorrelationFilter uses. */
    private static final String MDC_REQUEST_ID = "requestId";

    /** Per-account reconciliation in short transactions. */
    private final BalanceReconciliationService reconciliation;
    /** Run, account and discrepancy counters. */
    private final CoinsReconciliationMetrics metrics;
    /** Accounts per batch. */
    private final int batchSize;

    /**
     * Creates the job with its batch size.
     * @param service coins reconciliation
     * @param runMetrics metrics of each run
     * @param accountsPerBatch accounts per batch, from 1 to 500
     */
    public CoinsReconciliationJob(BalanceReconciliationService service, CoinsReconciliationMetrics runMetrics,
                                  @Value("${app.coins.reconciliation.batch-size:200}") int accountsPerBatch) {
        this.reconciliation = service;
        this.metrics = runMetrics;
        this.batchSize = accountsPerBatch;
    }

    /**
     * Visits every account. Without an HTTP request there is no traceparent:
     * the run carries its own requestId so its log lines can be grouped.
     * @return summary of the run
     */
    @Scheduled(cron = "${app.coins.reconciliation.cron:0 0 4 * * *}", zone = "UTC")
    public CoinsReconciliationRunSummary run() {
        MDC.put(MDC_REQUEST_ID, "coins-reconciliation-" + UUID.randomUUID());
        try {
            CoinsReconciliationRunSummary summary = reconcileCountingFailure();
            metrics.runCompleted(summary);
            log.info("Coins reconciliation finished: {} accounts, {} consistent, {} discrepancies, {} inconclusive",
                    summary.checkedAccounts(), summary.consistentAccounts(), summary.discrepancyAccounts(),
                    summary.inconclusiveAccounts());
            return summary;
        } finally {
            MDC.remove(MDC_REQUEST_ID);
        }
    }

    // Only the reconciliation decides "failed", never an error in the metrics.
    private CoinsReconciliationRunSummary reconcileCountingFailure() {
        try {
            return reconciliation.reconcileAll(batchSize);
        } catch (RuntimeException | Error failure) {
            metrics.runFailed();
            throw failure;
        }
    }
}
