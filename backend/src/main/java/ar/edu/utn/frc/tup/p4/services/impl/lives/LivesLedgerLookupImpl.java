package ar.edu.utn.frc.tup.p4.services.impl.lives;

import ar.edu.utn.frc.tup.p4.entity.lives.LivesLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.repositories.lives.LivesLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerLookup;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;

/**
 * Reads straight from the repository: no flag, so it exists wherever the
 * repository does.
 */
@Service
@RequiredArgsConstructor
public class LivesLedgerLookupImpl implements LivesLedgerLookup {

    /** Its repository. */
    private final LivesLedgerRepository ledger;

    /** {@inheritDoc} */
    @Override
    public List<LivesLedgerEntryEntity> findAttemptEntries(UUID accountId, String attemptId) {
        return ledger.findAllByAccountAndReference(accountId, attemptId);
    }
}
