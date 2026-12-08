package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * How one request ended.
 * @param response the answer
 * @param replayed true when an earlier request already ran the operation
 */
public record CoinGrantOutcome(CoinGrantResponse response, boolean replayed) {
}
