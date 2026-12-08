package ar.edu.utn.frc.tup.p4.services.inventory;

import java.util.List;

/**
 * Which equipped items a challenge may reserve, on top of the scope rule. It is
 * the inventory-side form of the request filter: inventory does not depend on
 * the web DTO.
 * @param itemsAllowed {@code false} reserves nothing; {@code null} means allowed
 * @param allowedEffects exact {@code item_effect} codes; null or empty allows all
 * @param maxItems cap of distinct instances; {@code null} means no cap
 */
public record ItemSelectionFilter(Boolean itemsAllowed, List<String> allowedEffects, Integer maxItems) {

    /**
     * The filter that changes nothing: the behaviour before the filter existed.
     * @return a filter with every field absent
     */
    public static ItemSelectionFilter none() {
        return new ItemSelectionFilter(null, null, null);
    }

    /**
     * Whether this filter rules out every item, without reading the inventory.
     * @return true when items are not allowed or the cap is not positive
     */
    public boolean allowsNothing() {
        return Boolean.FALSE.equals(itemsAllowed) || (maxItems != null && maxItems <= 0);
    }

    /**
     * Whether an effect passes the allowed list.
     * @param itemEffect {@code item_effect} of an item, may be null
     * @return true when the list is absent or empty, or has the exact code
     */
    public boolean allowsEffect(String itemEffect) {
        return allowedEffects == null || allowedEffects.isEmpty()
                || itemEffect != null && allowedEffects.contains(itemEffect);
    }
}
