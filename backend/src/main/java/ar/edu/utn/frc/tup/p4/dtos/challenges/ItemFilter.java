package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.util.List;

/**
 * Optional item filter of {@code POST .../challenge-reservations}: the policy
 * the teacher set for that challenge version (issue #188, Motor G09-HU43).
 * Every field is optional.
 * @param itemsAllowed {@code false} reserves no item; absent means {@code true}
 * @param allowedEffects allowed effects (exact match); empty or absent allows all; at most
 *                       {@link #MAX_ALLOWED_EFFECTS}
 * @param maxItems cap of distinct instances; {@code 0} reserves none; absent
 *                 means no cap
 */
@SuppressWarnings("PMD.CommentSize")
public record ItemFilter(
        @JsonProperty("items_allowed")
        @JsonDeserialize(using = StrictBooleanDeserializer.class) Boolean itemsAllowed,
        @Size(max = ItemFilter.MAX_ALLOWED_EFFECTS)
        @JsonProperty("allowed_effects") List<@NotBlank String> allowedEffects,
        @Min(0) @JsonProperty("max_items")
        @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer maxItems) {

    /**
     * Longest list of allowed effects: far above the effects an item can have, it only keeps the
     * body bounded. A longer list is INVALID_REQUEST, like any other malformed filter.
     */
    public static final int MAX_ALLOWED_EFFECTS = 50;
}
