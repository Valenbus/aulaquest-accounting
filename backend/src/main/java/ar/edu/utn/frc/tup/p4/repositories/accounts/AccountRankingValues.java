package ar.edu.utn.frc.tup.p4.repositories.accounts;

/**
 * Minimal projection for the ranking consumer.
 * @param studentId external student identity
 * @param totalLivesLost historical losses
 */
public record AccountRankingValues(String studentId, int totalLivesLost) {
}
