package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.CohortArchiveIncompleteException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveUnit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveWorker;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Stable keyset traversal; each account call crosses a separate transactional bean boundary. */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountArchiveWorkerImpl implements AccountArchiveWorker {
    private static final int BATCH_SIZE = 50;
    private static final Logger LOGGER = LoggerFactory.getLogger(AccountArchiveWorkerImpl.class);

    private final AccountAccessService accounts;
    private final AccountArchiveUnit unit;
    private final CohortArchiveControl control;
    private final AccountLifecycleAudit audit;
    private final AccountLifecycleMetrics metrics;

    @Override
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void runCohort(String courseCohortId) {
        Optional<CohortArchiveWork> pending = control.pendingWork(courseCohortId);
        if (pending.isEmpty()) {
            return;
        }
        UUID cursor = null;
        int failedAccountCount = 0;
        while (true) {
            List<UUID> batch = accounts.findAccountIdsByCohort(courseCohortId, cursor, BATCH_SIZE);
            if (batch.isEmpty()) {
                break;
            }
            for (UUID accountId : batch) {
                try {
                    unit.archive(accountId, pending.get().archivedAt());
                } catch (RuntimeException exception) {
                    failedAccountCount++;
                    metrics.archiveFailed();
                    LOGGER.error("Account {} remains pending while archiving cohort {}",
                            accountId, courseCohortId, exception);
                }
            }
            cursor = batch.get(batch.size() - 1);
        }
        if (!control.completeIfArchived(courseCohortId)) {
            audit.cohortArchiveIncomplete(courseCohortId, failedAccountCount);
            throw new CohortArchiveIncompleteException(courseCohortId);
        }
        audit.cohortArchived(courseCohortId);
    }
}
