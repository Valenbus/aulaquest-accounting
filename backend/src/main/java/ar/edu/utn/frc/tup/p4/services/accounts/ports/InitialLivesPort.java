package ar.edu.utn.frc.tup.p4.services.accounts.ports;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;

/** Required by accounts; person 3 supplies the real implementation or adapter to their existing service. */
public interface InitialLivesPort {

    /**
     * Initializes lives exactly once with INITIAL_CREDIT and common outbox atomically.
     * Joins the caller's creation transaction; never REQUIRES_NEW or HTTP.
     * Accounts starts all counters at zero; this collaborator is the sole initial currentLives writer.
     * Any failure propagates and rolls back the complete creation; never report partial success.
     * @param newAccount newly persisted account owned by this transaction
     * @param parameters effective PAR-12 snapshot
     * @param enrollmentReference external enrollment id proposed as INITIAL_CREDIT sourceReferenceId
     */
    void initialize(StudentAccount newAccount, LifeParameters parameters, String enrollmentReference);
}
