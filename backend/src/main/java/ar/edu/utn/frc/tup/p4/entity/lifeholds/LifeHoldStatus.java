package ar.edu.utn.frc.tup.p4.entity.lifeholds;

/**
 * Lifecycle state of a life hold.
 * Only PENDING accepts transitions; the other two are terminal.
 */
public enum LifeHoldStatus {
    /** The life is reserved while the student attempts the challenge. */
    PENDING,
    /** The life was lost: deducted from currentLives and booked. */
    COMMITTED,
    /** The reservation was released without cost. */
    RELEASED
}
