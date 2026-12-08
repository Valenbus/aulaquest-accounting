package ar.edu.utn.frc.tup.p4.dtos.inventory;

import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * One item reserved for a challenge attempt, also used in the reservation
 * response.
 * @param itemInstanceId identifier of the reserved instance
 * @param effect denormalized item effect, needed by Motor while the challenge runs
 * @param multiplier purchased factor Motor applies; null when the item has none
 */
public record ReservedItem(@JsonProperty("item_instance_id") UUID itemInstanceId, String effect,
                           BigDecimal multiplier) {
}
