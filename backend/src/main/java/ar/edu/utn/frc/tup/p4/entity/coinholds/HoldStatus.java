package ar.edu.utn.frc.tup.p4.entity.coinholds;

/** Lifecycle states of a coin hold. */
public enum HoldStatus {
    /** Coins are frozen, waiting for Market to confirm or release them. */
    PENDING,
    /** The purchase or auction was confirmed and the coins were debited. */
    COMMITTED,
    /** The coins were returned to the student's available balance. */
    RELEASED
}
