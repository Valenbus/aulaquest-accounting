package ar.edu.utn.frc.tup.p4.services.impl.audit;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.audit.ArchivedCohort;
import ar.edu.utn.frc.tup.p4.dtos.audit.CohortRetention;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionParameters;
import ar.edu.utn.frc.tup.p4.dtos.audit.RetentionStage;
import ar.edu.utn.frc.tup.p4.exceptions.audit.InvalidRetentionParameterException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.audit.AuditRetentionPurger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics;
import ar.edu.utn.frc.tup.p4.services.audit.AuditMetrics.RetentionRun;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionSchedule;
import ar.edu.utn.frc.tup.p4.services.audit.AuditRetentionTables;
import java.time.DateTimeException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes audit rows once a day for archived cohorts without active participants
 * whose retention period has expired (B2, docs/observability/audit.md, "Retention").
 * There is no warning period. The job reads each organization's PAR-16 separately;
 * without a valid period, it deletes nothing for that organization. It deletes in
 * short batches, table by table, and records AUDIT_RETENTION_PURGED with the number
 * of rows removed for each cohort, including partial failures. A repeated run is
 * idempotent: an empty cohort produces no additional audit line.
 */
@Component
@ConditionalOnProperty(name = "app.audit.retention.enabled", havingValue = "true")
@Slf4j
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class AuditRetentionJob {

    /** Action recorded for each cohort purge. */
    public static final String ACTION = "AUDIT_RETENTION_PURGED";

    /** Reason recorded when a failure interrupts a cohort purge. */
    public static final String INTERRUPTED = "PURGE_INTERRUPTED";

    /** Minimum batch size: one row. */
    private static final int MIN_BATCH_SIZE = 1;

    /** Severity of a run that could not read the database. */
    private static final int DATABASE_SEVERITY = 3;

    /** Severity of an unexpected failure, the worst one. */
    private static final int WORST_SEVERITY = 4;

    /** Effective PAR-16 for each organization, from Backoffice. */
    private final RetentionParametersClient parameters;
    /** Retention stage of each archived cohort. */
    private final AuditRetentionSchedule schedule;
    /** Batched deletion. */
    private final AuditRetentionPurger purger;
    /** Audit line for each purged cohort. */
    private final AuditLogger auditLogger;
    /** Deleted rows and job runs. */
    private final AuditMetrics metrics;
    /** Rows per batch. */
    private final int batchSize;

    /**
     * Builds the job.
     * @param periods PAR-16 client
     * @param calendar cohort retention calculator
     * @param deleter batched deletion port
     * @param audit shared audit writer
     * @param auditMetrics audit metrics
     * @param rowsPerBatch rows per batch, at least one
     */
    @SuppressWarnings("PMD.ExcessiveParameterList") // one collaborator each, plus the batch size
    public AuditRetentionJob(RetentionParametersClient periods, AuditRetentionSchedule calendar,
                             AuditRetentionPurger deleter, AuditLogger audit, AuditMetrics auditMetrics,
                             @Value("${app.audit.retention.batch-size:1000}") int rowsPerBatch) {
        if (rowsPerBatch < MIN_BATCH_SIZE) {
            throw new IllegalArgumentException("app.audit.retention.batch-size must be at least 1");
        }
        this.parameters = periods;
        this.schedule = calendar;
        this.purger = deleter;
        this.auditLogger = audit;
        this.metrics = auditMetrics;
        this.batchSize = rowsPerBatch;
    }

    /**
     * Reads the archived-cohort snapshot once, then processes each organization with its own
     * PAR-16. A failure for one organization does not stop the others.
     * @return total rows deleted
     */
    @Scheduled(cron = "${app.audit.retention.cron:0 30 5 * * *}", zone = "UTC")
    public long run() {
        Map<String, List<ArchivedCohort>> cohortsByOrganization;
        try {
            cohortsByOrganization = schedule.completedByOrganization();
        } catch (DataAccessException exception) {
            log.warn("Audit retention: could not read archived cohorts; nothing was deleted: {}",
                    exception.toString());
            metrics.retentionRunFinished(RetentionRun.DATABASE_FAILURE);
            return 0;
        }
        long deleted = 0;
        RetentionRun outcome = RetentionRun.COMPLETED;
        for (Map.Entry<String, List<ArchivedCohort>> entry : cohortsByOrganization.entrySet()) {
            OrganizationRun organization = runIsolated(entry.getKey(), entry.getValue());
            deleted += organization.rows();
            outcome = worse(outcome, organization.outcome());
        }
        metrics.retentionRunFinished(outcome);
        return deleted;
    }

    /**
     * Result of processing one organization.
     * @param rows deleted rows
     * @param outcome run outcome
     */
    private record OrganizationRun(long rows, RetentionRun outcome) {
    }

    // An unexpected failure of one organization (a malformed id, a bug) never
    // stops the others: it is logged and that organization deletes nothing more.
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // isolates organizations
    private OrganizationRun runIsolated(String organizationId, List<ArchivedCohort> archivedCohorts) {
        try {
            return runOrganization(organizationId, archivedCohorts);
        } catch (RuntimeException exception) {
            log.error("Audit retention: unexpected failure for organization {}; the other organizations go on",
                    organizationId, exception);
            return new OrganizationRun(0, RetentionRun.UNEXPECTED_FAILURE);
        }
    }

    // Keep each organization's token, deletions and audit line inside the same context.
    private OrganizationRun runOrganization(String organizationId, List<ArchivedCohort> archivedCohorts) {
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organizationId)) {
            RetentionParameters periods;
            try {
                periods = parameters.fetch();
            } catch (GatewayCallException exception) {
                log.warn("Audit retention: Backoffice did not return PAR-16 for organization {}; nothing was "
                        + "deleted for it: {}", organizationId, exception.getMessage());
                return new OrganizationRun(0, RetentionRun.BACKOFFICE_UNAVAILABLE);
            } catch (InvalidRetentionParameterException exception) {
                log.warn("Audit retention: PAR-16 is invalid for organization {}; nothing was deleted for it: {}",
                        organizationId, exception.getMessage());
                return new OrganizationRun(0, RetentionRun.INVALID_PARAMETERS);
            }
            List<CohortRetention> expired;
            try {
                expired = expired(archivedCohorts, periods);
            } catch (DateTimeException exception) {
                // A period outside the supported date range is not safe for deletion.
                log.warn("Audit retention: PAR-16 ({} years) is out of range for organization {}; nothing was "
                        + "deleted for it: {}", periods.retentionYears(), organizationId, exception.getMessage());
                return new OrganizationRun(0, RetentionRun.INVALID_PARAMETERS);
            }
            long deleted = 0;
            boolean failed = false;
            for (CohortRetention cohort : expired) {
                CohortPurge purge = purgeAndAudit(cohort, periods);
                failed |= purge.interrupted();
                deleted += purge.rows();
            }
            return new OrganizationRun(deleted, failed ? RetentionRun.DATABASE_FAILURE : RetentionRun.COMPLETED);
        }
    }

    // Count each run once using its worst organization outcome.
    private static RetentionRun worse(RetentionRun current, RetentionRun other) {
        return severity(other) > severity(current) ? other : current;
    }

    private static int severity(RetentionRun run) {
        return switch (run) {
            case COMPLETED -> 0;
            case BACKOFFICE_UNAVAILABLE -> 1;
            case INVALID_PARAMETERS -> 2;
            case DATABASE_FAILURE -> DATABASE_SEVERITY;
            case UNEXPECTED_FAILURE -> WORST_SEVERITY;
        };
    }

    /**
     * Result of purging one cohort.
     * @param rows deleted rows, including rows removed before a failure
     * @param interrupted whether a failure stopped the purge
     */
    private record CohortPurge(long rows, boolean interrupted) {
    }

    // Purge a cohort and record the rows already deleted even if a later batch fails.
    private CohortPurge purgeAndAudit(CohortRetention cohort, RetentionParameters periods) {
        Map<String, Long> purged = new LinkedHashMap<>();
        boolean interrupted = false;
        try {
            purge(cohort, purged);
        } catch (DataAccessException exception) {
            interrupted = true;
            log.warn("Audit retention: could not empty cohort {}; remaining rows will be retried on the next run: {}",
                    cohort.cohort().courseCohortId(), exception.toString());
        }
        audit(cohort, periods, purged, interrupted);
        return new CohortPurge(total(purged), interrupted);
    }

    private List<CohortRetention> expired(List<ArchivedCohort> archivedCohorts, RetentionParameters periods) {
        return schedule.stages(archivedCohorts, periods).stream()
                .filter(cohort -> cohort.stage() == RetentionStage.EXPIRED)
                .toList();
    }

    // Track each committed batch so a later failure does not hide completed deletions.
    private void purge(CohortRetention cohort, Map<String, Long> purged) {
        String cohortId = cohort.cohort().courseCohortId();
        String organizationId = cohort.cohort().organizationId();
        for (AuditRetentionTables.Table table : AuditRetentionTables.COVERED) {
            int deleted;
            do {
                deleted = purger.purgeBatch(table, organizationId, cohortId, batchSize);
                if (deleted > 0) {
                    metrics.retentionPurged(table.name(), deleted);
                    purged.merge(table.name(), (long) deleted, Long::sum);
                }
            } while (deleted == batchSize);
        }
    }

    // Record one line per cohort with the completed deletions, including interrupted purges.
    private void audit(CohortRetention cohort, RetentionParameters periods, Map<String, Long> purged,
                       boolean interrupted) {
        long total = total(purged);
        if (total == 0) {
            return;
        }
        String cohortId = cohort.cohort().courseCohortId();
        AuditEvent.Builder line = AuditEvent.of(ACTION, AuditActor.system(), AuditResult.SUCCESS)
                .detail("courseCohortId", cohortId)
                .detail("retentionYears", periods.retentionYears())
                .detail("expiresAt", cohort.expiresAt());
        if (interrupted) {
            line.reason(INTERRUPTED);
        }
        purged.forEach((table, rows) -> line.detail(detailKey(table), rows));
        auditLogger.recordNow(line.detail("rows", total).build());
        log.info("Audit retention: cohort {} {}, {} rows deleted", cohortId,
                interrupted ? "partially purged" : "purged", total);
    }

    private static long total(Map<String, Long> purged) {
        return purged.values().stream().mapToLong(Long::longValue).sum();
    }

    // Audit detail keys use camel case: coins_ledgers_audit becomes coinsLedgersAudit.
    private static String detailKey(String table) {
        String[] words = table.split("_");
        StringBuilder key = new StringBuilder(words[0]);
        for (int index = 1; index < words.length; index++) {
            key.append(Character.toUpperCase(words[index].charAt(0))).append(words[index].substring(1));
        }
        return key.toString();
    }
}
