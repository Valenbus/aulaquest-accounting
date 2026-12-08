package ar.edu.utn.frc.tup.p4.entity.inventory;

import java.util.Objects;

/**
 * Row of the backpack where the student equipped an item: it decides which
 * challenges the item enters. Which rows an item admits depends on its
 * {@link ApplicableChallengeScope}, which every item has. Whether it also
 * enters an exam is the item's usable_in_exams, not a
 * row (tpi-market#352).
 */
public enum EquipmentRow {
    /** The item enters only practical challenges. */
    PRACTICAL,
    /** The item enters only theoretical challenges. */
    THEORETICAL,
    /** The item enters practical and theoretical challenges (only scope ALL). */
    ALL_CHALLENGES;

    /**
     * Whether an item of this scope can be equipped in this row.
     * @param scope scope of the item, never null
     * @return true if the row is valid for the scope
     */
    public boolean admits(ApplicableChallengeScope scope) {
        return switch (Objects.requireNonNull(scope, "scope")) {
            case ALL -> true;
            case PRACTICAL_ONLY -> this == PRACTICAL;
            case THEORETICAL_ONLY -> this == THEORETICAL;
        };
    }

    /**
     * The row of a request that does not name one (the equip command over
     * Kafka): the row that matches the scope of the item.
     * @param scope scope of the item, never null
     * @return PRACTICAL, THEORETICAL or ALL_CHALLENGES, never null
     */
    public static EquipmentRow defaultRowFor(ApplicableChallengeScope scope) {
        return switch (Objects.requireNonNull(scope, "scope")) {
            case ALL -> ALL_CHALLENGES;
            case PRACTICAL_ONLY -> PRACTICAL;
            case THEORETICAL_ONLY -> THEORETICAL;
        };
    }
}
