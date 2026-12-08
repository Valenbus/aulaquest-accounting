package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.configs.AccountArchiveExecutionConfiguration;
import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAccepted;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.tracing.TracePropagation;
import org.springframework.beans.factory.annotation.Qualifier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.task.TaskExecutor;
import org.springframework.core.task.TaskRejectedException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Starts accepted jobs after commit and resumes pending jobs after process restart. */
@Component
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountArchiveRecoveryDispatcher {
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountArchiveRecoveryDispatcher.class);

    private final AccountArchiveWorker worker;
    private final CohortArchiveControl control;
    private final TracePropagation tracePropagation;
    private final TaskExecutor accountArchiveExecutor;
    private final AccountLifecycleMetrics metrics;

    /** Explicit constructor keeps the dedicated executor qualifier unambiguous. */
    public AccountArchiveRecoveryDispatcher(AccountArchiveWorker archiveWorker,
                                            CohortArchiveControl archiveControl,
                                            TracePropagation tracing,
                                            @Qualifier(AccountArchiveExecutionConfiguration.ACCOUNT_ARCHIVE_EXECUTOR)
                                            TaskExecutor archiveExecutor,
                                            AccountLifecycleMetrics lifecycleMetrics) {
        this.worker = archiveWorker;
        this.control = archiveControl;
        this.tracePropagation = tracing;
        this.accountArchiveExecutor = archiveExecutor;
        this.metrics = lifecycleMetrics;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterAcceptance(CohortArchiveAccepted accepted) {
        String organizationId = OrganizationContext.require();
        String traceparent = tracePropagation.currentTraceparent().orElse(null);
        try {
            accountArchiveExecutor.execute(() -> runAccepted(accepted.courseCohortId(), organizationId, traceparent));
        } catch (TaskRejectedException exception) {
            LOGGER.warn("Cohort archive dispatch was rejected for {}; scheduled recovery will retry it",
                    accepted.courseCohortId(), exception);
        }
    }

    private void runAccepted(String courseCohortId, String organizationId, String traceparent) {
        try (OrganizationContext.Scope ignored = OrganizationContext.open(organizationId)) {
            tracePropagation.continueTrace(traceparent, "account-archive", () -> tryRun(courseCohortId));
        }
    }

    /**
     * At startup there is no trace to inherit: the recovery runs in its own, on
     * the archive executor and not on the thread of ApplicationReadyEvent (JOB-04):
     * Spring Boot publishes the readiness only after every listener of that event
     * returns, so archiving big cohorts there kept the service out of traffic.
     */
    @EventListener(ApplicationReadyEvent.class)
    public void afterStartup() {
        try {
            accountArchiveExecutor.execute(() ->
                    tracePropagation.newTrace("account-archive-recovery", this::retryAll));
        } catch (TaskRejectedException exception) {
            LOGGER.warn("Startup archive recovery was rejected by the executor; the scheduled retry takes it",
                    exception);
        }
    }

    /**
     * Supervisor (plan de resiliencia, 6.11): un archivado que fallo despues del
     * commit queda PENDING y, sin esto, solo se retomaba al reiniciar; mientras
     * tanto la cohorte rechaza matriculas. Archivar es idempotente por cuenta
     * (una ya archivada se saltea bajo lock), asi que repetir una cohorte, aun en
     * paralelo con el disparo despues del commit, solo repite trabajo. Arranca
     * despues de la recuperacion de afterStartup y, como todo job, con su traza.
     */
    @Scheduled(initialDelayString = "${app.accounts.archive-retry-fixed-delay:300000}",
            fixedDelayString = "${app.accounts.archive-retry-fixed-delay:300000}")
    public void retryPending() {
        retryAll();
    }

    // The gauge keeps the cohorts this check could not complete (#511, COIN-04): one that stays
    // PENDING keeps it above 0 until someone fixes the account that blocks it.
    private void retryAll() {
        int stillPending = 0;
        for (CohortArchiveWork work : control.pendingWork()) {
            if (!tryRun(work)) {
                stillPending++;
            }
        }
        metrics.pendingArchives(stillPending);
    }

    // A pending job runs in the organization saved with it, never in one of a request.
    private boolean tryRun(CohortArchiveWork work) {
        try (OrganizationContext.Scope ignored = OrganizationContext.open(work.organizationId())) {
            return tryRun(work.courseCohortId());
        }
    }

    private boolean tryRun(String courseCohortId) {
        try {
            worker.runCohort(courseCohortId);
            return true;
        } catch (RuntimeException exception) {
            LOGGER.error("Cohort archive remains pending for {}", courseCohortId, exception);
            return false;
        }
    }
}
