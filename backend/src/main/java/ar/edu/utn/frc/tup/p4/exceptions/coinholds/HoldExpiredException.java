package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/**
 * The hold is still PENDING but already expired: the expiration job has not
 * released it yet. Answered like any hold that is no longer PENDING
 * (INVALID_HOLD_STATE), with its own message so the log shows the real cause.
 */
public final class HoldExpiredException extends InvalidHoldStateException {

    private static final long serialVersionUID = 1L;

    /** When the hold expired. */
    private final Instant expiresAt;

    /**
     * Creates the error for a PENDING hold whose expiration already passed.
     * @param expiredHoldId hold that expired
     * @param expiration when it expired
     */
    public HoldExpiredException(UUID expiredHoldId, Instant expiration) {
        super(expiredHoldId, HoldStatus.PENDING, "Coin hold already expired");
        this.expiresAt = Objects.requireNonNull(expiration, "expiresAt");
    }

    /** @return when the hold expired */
    public Instant getExpiresAt() {
        return expiresAt;
    }
}
