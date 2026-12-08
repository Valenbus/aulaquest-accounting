package ar.edu.utn.frc.tup.p4.dtos.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

/**
 * One instance of the equipment selection and the row of the backpack where it
 * goes. The same shape travels in the request and in the response.
 * @param itemInstanceId identifier of the instance
 * @param row where it is equipped; it decides which challenges reserve it
 */
public record EquipSelectionItem(
        @JsonProperty("item_instance_id") @NotNull UUID itemInstanceId,
        @NotNull EquipmentRow row) {
}
