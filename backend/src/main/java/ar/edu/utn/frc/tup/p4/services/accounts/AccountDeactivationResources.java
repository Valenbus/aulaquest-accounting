package ar.edu.utn.frc.tup.p4.services.accounts;

/** Shared person-1 coordination before either individual or cohort deactivation. */
public interface AccountDeactivationResources {
    /** Calls resource owners in order and verifies reservations are gone in the caller's transaction. */
    void release(StudentAccount account, AccountDeactivationContext context);
}
