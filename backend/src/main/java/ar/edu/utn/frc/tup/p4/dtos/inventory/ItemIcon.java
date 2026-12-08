package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Icon of an item as the professor chose it in Mercado (tpi-accounting#390, DEC-046 of Mercado),
 * already checked. The icon is cosmetic: a value Accounting cannot use is dropped and the item is
 * credited all the same, because rejecting it would leave a paid purchase without its item.
 * @param shape icon shape, from 1 to the top of the item type; null when absent or dropped
 * @param variant icon color, one of the UI kit variants; null when absent or dropped
 * @param ignoredFields wire names of the icon fields that arrived but could not be used, for the log
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemIcon(Integer shape, String variant, List<String> ignoredFields) {

    /** No icon: an item credited before #390, or a confirmation without it. */
    public static final ItemIcon NONE = new ItemIcon(null, null, List.of());

    /** Highest shape of each item type that has a choice of shape (Mercado, DEC-046). */
    private static final Map<String, Integer> MAX_SHAPE = Map.of("SHIELD", 4, "BOOST_XP", 3, "BOOST_COINS", 3);

    /** Variants of GenericItemIcon in @2026-p4-fe/ui 0.11.1. */
    private static final Set<String> VARIANTS = Set.of("default", "azure", "amethyst", "amber", "emerald",
            "crimson");

    /**
     * Copies the list, so the record cannot change after it is built.
     * @param shape icon shape
     * @param variant icon color
     * @param ignoredFields dropped fields
     */
    public ItemIcon {
        ignoredFields = List.copyOf(ignoredFields);
    }

    /**
     * Reads the two icon fields of an ITEM_CONFIRMED. A shape has to be a whole number between 1 and
     * the top of its item type (an item type without a choice of shape takes none), and a variant one
     * of the UI kit's texts, exactly. Anything else, of any JSON type, is dropped.
     * @param itemType item type of the confirmation
     * @param shape raw icon_shape, maybe null
     * @param variant raw icon_variant, maybe null
     * @return the usable icon, with the dropped fields
     */
    public static ItemIcon from(String itemType, JsonNode shape, JsonNode variant) {
        List<String> ignored = new ArrayList<>();
        Integer usableShape = null;
        if (present(shape)) {
            Integer top = itemType == null ? null : MAX_SHAPE.get(itemType);
            // canConvertToInt: a whole number too big for an int (99999999999)
            // would overflow intValue() and could fall inside the range.
            if (top != null && shape.isIntegralNumber() && shape.canConvertToInt()
                    && shape.intValue() >= 1 && shape.intValue() <= top) {
                usableShape = shape.intValue();
            } else {
                ignored.add("icon_shape");
            }
        }
        String usableVariant = null;
        if (present(variant)) {
            if (variant.isTextual() && VARIANTS.contains(variant.textValue())) {
                usableVariant = variant.textValue();
            } else {
                ignored.add("icon_variant");
            }
        }
        return new ItemIcon(usableShape, usableVariant, ignored);
    }

    private static boolean present(JsonNode node) {
        return node != null && !node.isNull() && !node.isMissingNode();
    }
}
