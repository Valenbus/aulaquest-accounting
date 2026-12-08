package ar.edu.utn.frc.tup.p4.services.accounts;

/** Acceptance only means the archive job is durable, not that its accounts are finished. */
public enum CohortArchiveAcceptance {
    ACCEPTED, ALREADY_PENDING, ALREADY_COMPLETED, ALREADY_PROCESSED
}
