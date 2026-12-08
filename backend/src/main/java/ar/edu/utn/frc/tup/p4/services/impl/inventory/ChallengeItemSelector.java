package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ContentType;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquippedItem;
import ar.edu.utn.frc.tup.p4.entity.inventory.BoostEffect;
import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemSelectionFilter;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;

/**
 * Decides which EQUIPPED items a challenge reserves, in this order: factor
 * of a boost, row, usable_in_exams in an exam, allowed effect, selection
 * order, one item per effect, then the teacher's cap. The sort comes before
 * one item per effect so the first of each effect wins, and that step comes
 * before the cap so the cap counts effects. Pure: reads and locks nothing.
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
final class ChallengeItemSelector {

    /**
     * Which items a capped selection keeps: oldest, fewest charges, then id.
     * A time based item has no charges: among equals it goes last (S3, #447).
     * D6: a time based item reserved by an open attempt is not available to
     * another open one. The id tie-break is the UUID order as signed longs:
     * an id that starts with 8 to f sorts before one that starts with 0 to 7.
     */
    private static final Comparator<EquippedItem> SELECTION_ORDER = Comparator
            .comparing(EquippedItem::createdDatetime, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EquippedItem::remainingUses, Comparator.nullsLast(Comparator.naturalOrder()))
            .thenComparing(EquippedItem::itemInstanceId);

    /**
     * Picks the items to reserve, one per effect; the cap counts effects.
     * @param equipped the EQUIPPED items of the account
     * @param contentType THEORETICAL or PRACTICAL
     * @param filter the teacher's item policy
     * @param isExam if true, only items usable in exams apply
     * @return the ids to reserve
     */
    static List<UUID> select(List<EquippedItem> equipped, String contentType, ItemSelectionFilter filter,
            boolean isExam) {
        List<EquippedItem> sorted = equipped.stream()
                .filter(ChallengeItemSelector::hasFactorIfBoost)
                .filter(item -> isApplicable(item.equippedRow(), contentType))
                .filter(item -> !isExam || item.usableInExams())
                .filter(item -> filter.allowsEffect(item.itemEffect()))
                .sorted(SELECTION_ORDER)
                .toList();
        Stream<EquippedItem> eligible = onePerEffect(sorted).stream();
        if (filter.maxItems() != null) {
            eligible = eligible.limit(filter.maxItems());
        }
        return eligible.map(EquippedItem::itemInstanceId).toList();
    }

    // Motor no puede aplicar un boost sin factor. Se descarta primero, asi no le
    // gana el lugar de su efecto ni del tope a uno que si lo tiene.
    private static boolean hasFactorIfBoost(EquippedItem item) {
        return !BoostEffect.isBoost(item.itemEffect()) || item.multiplier() != null;
    }

    // Goes through the sorted list: the first item of each effect wins. An
    // item without effect is not grouped. It must run after the sort and
    // before the cap, so the cap counts effects.
    private static List<EquippedItem> onePerEffect(List<EquippedItem> sorted) {
        Set<String> seenEffects = new HashSet<>();
        List<EquippedItem> result = new ArrayList<>();
        for (EquippedItem item : sorted) {
            if (item.itemEffect() == null || seenEffects.add(item.itemEffect())) {
                result.add(item);
            }
        }
        return result;
    }

    // Un item EQUIPPED siempre tiene fila (chk_inventory_items_equipped_row); si
    // igual llegara uno sin fila, no entra a ningun desafio.
    private static boolean isApplicable(EquipmentRow row, String contentType) {
        if (row == null) {
            return false;
        }
        return switch (row) {
            case PRACTICAL -> ContentType.PRACTICAL.name().equals(contentType);
            case THEORETICAL -> ContentType.THEORETICAL.name().equals(contentType);
            case ALL_CHALLENGES -> true;
        };
    }
}
