package ar.edu.utn.frc.tup.p4.entity.inventory;

/**
 * Scope restricting which challenges an item applies to. Whether it
 * also applies to exams is not a scope: it is the item's own
 * usable_in_exams (tpi-market#352).
 */
public enum ApplicableChallengeScope {
    /** The item applies to practical and theoretical challenges. */
    ALL,
    /** The item applies only to practical challenges. */
    PRACTICAL_ONLY,
    /** The item applies only to theoretical challenges. */
    THEORETICAL_ONLY
}
