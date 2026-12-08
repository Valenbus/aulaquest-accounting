package ar.edu.utn.frc.tup.p4.services.coinholds;

/**
 * Outcome of one run of the coin hold expiration job.
 * @param listed expired PENDING holds read in the batch
 * @param expired holds released with TTL_EXPIRED
 * @param failed holds whose expiration failed; retried on the next run
 */
public record CoinHoldExpirationRun(int listed, int expired, int failed) {
}
