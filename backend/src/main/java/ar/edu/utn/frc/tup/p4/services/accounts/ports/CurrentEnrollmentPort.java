package ar.edu.utn.frc.tup.p4.services.accounts.ports;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;

/**
 * Establishes that an enrollment event is still current before the account changes.
 * Since 2026-09-27 the Courses event stream is the source of truth (no synchronous endpoint
 * exists in Courses); a remote adapter can replace the local one without touching the service.
 */
public interface CurrentEnrollmentPort {
    /** Rejects stale, unverifiable or unavailable enrollment state it is able to detect. */
    void requireCurrent(AccountKey key, String enrollmentId);
}
