package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

/**
 * Item instances of the active accounts of a cohort, by their state now. It is a snapshot: the
 * window of the summary does not apply to it.
 * @param available bought and not equipped
 * @param equipped equipped for the next challenge
 * @param reserved reserved by a challenge in progress
 * @param consumed every charge spent
 * @param revoked revoked by Mercado
 */
public record EconomyItemsSummary(long available, long equipped, long reserved, long consumed, long revoked) {
}
