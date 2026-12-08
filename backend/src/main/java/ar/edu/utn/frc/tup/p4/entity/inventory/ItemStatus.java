package ar.edu.utn.frc.tup.p4.entity.inventory;

/** Lifecycle states of a single inventory item instance. */
public enum ItemStatus {
    /** Bought or released, not equipped and not reserved for any challenge. */
    AVAILABLE,
    /** Selected by Roadmap, ready to be reserved when a challenge starts. */
    EQUIPPED,
    /** Frozen while the student's challenge attempt is in progress. */
    RESERVED,
    /** Spent its last charge; terminal, never changes state again. */
    CONSUMED,
    /** The purchase was not completed and Market asked to take the item back; terminal. */
    REVOKED
}
