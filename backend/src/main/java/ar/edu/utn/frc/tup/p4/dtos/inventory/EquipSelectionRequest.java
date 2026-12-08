package ar.edu.utn.frc.tup.p4.dtos.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * The equipment selection a student confirms: the complete set of instances
 * that must end up EQUIPPED, each with its row. An empty list unequips
 * everything, so it is a valid request. A duplicated id counts once, with the
 * row of its first occurrence.
 * @param items the whole selection, never null
 */
public record EquipSelectionRequest(
        @NotNull
        @Size(max = EquipSelectionRequest.MAX_ITEMS)
        List<@NotNull @Valid EquipSelectionItem> items) {

    /** Upper bound of one request; an inventory of a cohort never gets near it. */
    public static final int MAX_ITEMS = 50;
}
