package ar.edu.utn.frc.tup.p4.repositories.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveJobEntity;

import java.util.List;
import java.util.Optional;

/** Person-1 storage for the cohort gate and pending archive jobs. */
public interface CohortArchiveJobRepository {
    CohortArchiveJobEntity lockOrCreate(String courseCohortId);
    Optional<CohortArchiveJobEntity> lock(String courseCohortId);
    Optional<CohortArchiveWork> pendingWork(String courseCohortId);
    List<CohortArchiveWork> pendingWork();

    /**
     * Reads, without a lock, whether Courses archived the cohort: true from the moment the archive
     * is accepted, also while its accounts are still being closed.
     * @param courseCohortId cohort to check
     * @return true if an archive was accepted for the cohort
     */
    boolean isArchived(String courseCohortId);

    void flush();
}
