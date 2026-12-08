package ar.edu.utn.frc.tup.p4.services.coinholds;

import java.util.UUID;

/** TTL expiration of one coin hold, driven by the expiration job. */
public interface CoinHoldExpirationService {

    /**
     * Releases a hold whose TTL passed (account locked first), with TTL_EXPIRED
     * and HOLD_EXPIRED in the caller's transaction. No ledger entry.
     * @param holdId hold listed as expired and PENDING
     * @return false when, once locked, it is missing, resolved or not due yet
     */
    boolean expireHold(UUID holdId);
}
