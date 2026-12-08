package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * What the attempt did to lives, coins and items.
 *
 * @param lives life block
 * @param coins coin block
 * @param items item block
 */
public record AttemptEffect(LivesEffect lives, CoinsEffect coins, ItemsEffect items) {
}
