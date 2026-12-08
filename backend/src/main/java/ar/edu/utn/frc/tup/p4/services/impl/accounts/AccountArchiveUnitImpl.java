package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountArchiveUnit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationResources;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

/** Archives one account; collaborator failures roll back only this account transaction. */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountArchiveUnitImpl implements AccountArchiveUnit {
    private final AccountAccessService accounts;
    private final AccountDeactivationResources deactivationResources;
    private final AccountLifecycleAudit audit;
    private final AccountLifecycleMetrics metrics;

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void archive(UUID accountId, Instant archivedAt) {
        StudentAccount account = accounts.lockById(accountId);
        if (!account.isActive() && account.getDeletionReason() == AccountDeletionReason.COURSE_ARCHIVED) {
            // Ni linea ni conteo: cada reintento de la corrida pasa otra vez por aca.
            return;
        }
        boolean wasActive = account.isActive();
        if (wasActive) {
            deactivationResources.release(account, AccountDeactivationContext.archived());
        } else if (account.getDeletionReason() != AccountDeletionReason.STUDENT_UNENROLLED) {
            throw new IllegalStateException("Inactive account has no valid deletion reason");
        }
        account.deactivate(AccountDeletionReason.COURSE_ARCHIVED, archivedAt);
        accounts.saveLocked(account);
        audit.archived(account, wasActive);
        metrics.processed(AccountLifecycleMetrics.Action.ARCHIVE, AccountLifecycleResult.ARCHIVED);
    }
}
