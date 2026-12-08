package ar.edu.utn.frc.tup.p4.dtos.challenges;

import java.util.List;

/**
 * Item block of the attempt effect.
 *
 * @param status knowledge of the block
 * @param entries transitions in order, null unless CONFIRMED
 */
public record ItemsEffect(
        EffectStatus status,
        List<ItemEffectEntry> entries) {
}
