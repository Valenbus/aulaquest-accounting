package ar.edu.utn.frc.tup.p4.dtos.challenges;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/**
 * Coin block of the attempt effect.
 *
 * @param status knowledge of the block
 * @param netAmount net coins, null unless CONFIRMED
 */
public record CoinsEffect(
        EffectStatus status,
        @JsonProperty("net_amount") BigDecimal netAmount) {
}
