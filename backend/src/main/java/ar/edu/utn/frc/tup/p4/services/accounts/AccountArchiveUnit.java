package ar.edu.utn.frc.tup.p4.services.accounts;

import java.time.Instant;
import java.util.UUID;

/** One account per independent transaction; called through the Spring proxy. */
public interface AccountArchiveUnit {
    void archive(UUID accountId, Instant archivedAt);
}
