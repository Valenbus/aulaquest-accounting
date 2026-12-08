package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;

import java.util.List;
import java.util.Optional;

/** Person-1 durable cohort gate and archive acceptance boundary. */
public interface CohortArchiveControl {
    CohortArchiveAcceptance accept(CourseCohortArchivedEvent event);
    Optional<CohortArchiveWork> pendingWork(String courseCohortId);
    List<CohortArchiveWork> pendingWork();
    boolean completeIfArchived(String courseCohortId);
}
