package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;


/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class CohortArchiveLookupImpl implements CohortArchiveLookup {

    /** Its repository. */
    private final CohortArchiveJobRepository archives;

    /** {@inheritDoc} */
    @Override
    public boolean isArchived(String courseCohortId) {
        return archives.isArchived(courseCohortId);
    }
}
