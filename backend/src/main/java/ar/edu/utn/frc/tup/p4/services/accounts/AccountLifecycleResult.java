package ar.edu.utn.frc.tup.p4.services.accounts;

/** Result after application processing; the transport acknowledges only after commit. */
public enum AccountLifecycleResult {
    CREATED, REACTIVATED, ALREADY_ACTIVE, DEACTIVATED, ALREADY_INACTIVE, ARCHIVED, ALREADY_ARCHIVED,
    ALREADY_PROCESSED
}
