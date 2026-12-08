package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.ReservedSnapshot;
import ar.edu.utn.frc.tup.p4.repositories.accounts.ReservedReconciliationRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics.HoldDomain;
import ar.edu.utn.frc.tup.p4.services.accounts.ReservedReconciliationMetrics.Reason;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Diagnostic of the reserved counters (#511, OBS-02): reserved_balance and
 * reserved_lives always have to equal the sum of the PENDING holds of their
 * account, and reserved_balance never goes above total_balance. A mismatch
 * leaves the available balance of the student reduced, and only shows up when
 * the account is deactivated. This job only diagnoses: one ERROR CRITICAL
 * line per account (a broken invariant, logs.md "Niveles") and its metric,
 * never a correction (CLAUDE.md, "nada de clamp").
 * Each kind of hold is one read-only statement, so it never locks an account.
 */
@Component
@ConditionalOnProperty(name = "app.accounts.reserved-reconciliation.enabled", havingValue = "true")
public class ReservedReconciliationJob {

    private static final Logger LOGGER = LoggerFactory.getLogger(ReservedReconciliationJob.class);

    /** At least one account per kind of hold has to be listed. */
    private static final int MIN_REPORTED = 1;

    /** The two read-only queries. */
    private final ReservedReconciliationRepository repository;

    /** Runs and discrepancies. */
    private final ReservedReconciliationMetrics metrics;

    /** One short read-only transaction per kind of hold. */
    private final TransactionTemplate readOnly;

    /** Most accounts listed per kind of hold in one run. */
    private final int maxReported;

    /**
     * Creates the job.
     * @param queries the read-only queries
     * @param runMetrics runs and discrepancies
     * @param manager transaction manager of the application
     * @param accountsPerKind most accounts listed per kind of hold, at least 1
     */
    public ReservedReconciliationJob(ReservedReconciliationRepository queries,
                                     ReservedReconciliationMetrics runMetrics,
                                     PlatformTransactionManager manager,
                                     @Value("${app.accounts.reserved-reconciliation.max-reported:500}")
                                     int accountsPerKind) {
        if (accountsPerKind < MIN_REPORTED) {
            throw new IllegalArgumentException("app.accounts.reserved-reconciliation.max-reported must be >= 1");
        }
        this.repository = queries;
        this.metrics = runMetrics;
        this.maxReported = accountsPerKind;
        this.readOnly = new TransactionTemplate(manager);
        this.readOnly.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.readOnly.setReadOnly(true);
    }

    /**
     * Checks every account, coins first and then lives.
     * @return how many accounts did not match, both kinds together
     */
    @Scheduled(cron = "${app.accounts.reserved-reconciliation.cron:0 45 4 * * *}", zone = "UTC")
    public int run() {
        int flagged;
        try {
            flagged = coins() + lives();
        } catch (RuntimeException failure) {
            metrics.runFailed();
            throw failure;
        }
        metrics.runCompleted();
        LOGGER.info("Reserved reconciliation finished: {} accounts do not match their PENDING holds", flagged);
        return flagged;
    }

    private int coins() {
        List<ReservedSnapshot> accounts = read(HoldDomain.COINHOLDS);
        for (ReservedSnapshot account : accounts) {
            if (account.pendingMismatch()) {
                report(HoldDomain.COINHOLDS, Reason.PENDING_MISMATCH, account);
            }
            if (account.reservedAboveTotal()) {
                report(HoldDomain.COINHOLDS, Reason.RESERVED_ABOVE_TOTAL, account);
            }
        }
        return accounts.size();
    }

    private int lives() {
        List<ReservedSnapshot> accounts = read(HoldDomain.LIFEHOLDS);
        for (ReservedSnapshot account : accounts) {
            report(HoldDomain.LIFEHOLDS, Reason.PENDING_MISMATCH, account);
        }
        return accounts.size();
    }

    private List<ReservedSnapshot> read(HoldDomain domain) {
        // One more than the limit tells whether the list was cut.
        List<ReservedSnapshot> accounts = readOnly.execute(status -> domain == HoldDomain.COINHOLDS
                ? repository.findCoinDiscrepancies(maxReported + 1)
                : repository.findLifeDiscrepancies(maxReported + 1));
        if (accounts == null) {
            return List.of();
        }
        if (accounts.size() > maxReported) {
            LOGGER.warn("RESERVED_RECONCILIATION_TRUNCATED domain={} detail=\"More than {} accounts do not match; "
                    + "only the first {} by id are listed and counted\"", domain.name().toLowerCase(Locale.ROOT),
                    maxReported, maxReported);
            metrics.listCut(domain);
            return accounts.subList(0, maxReported);
        }
        return accounts;
    }

    private void report(HoldDomain domain, Reason reason, ReservedSnapshot account) {
        LOGGER.error("CRITICAL: RESERVED_RECONCILIATION_DISCREPANCY domain={} reason={} organization={} "
                        + "account={} student={} course={} reserved={} pendingHolds={} total={}",
                domain.name().toLowerCase(Locale.ROOT), reason.name().toLowerCase(Locale.ROOT),
                account.organizationId(), account.accountId(), account.studentId(), account.courseCohortId(),
                account.reserved(), account.pendingHolds(), account.total());
        metrics.discrepancy(domain, reason);
    }
}
