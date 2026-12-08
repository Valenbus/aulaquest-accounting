package ar.edu.utn.frc.tup.p4.dtos.coinholds;

/**
 * Result of a synchronous hold operation, indicating whether it was a replay.
 *
 * @param <T> response body type
 * @param body response body
 * @param isReplay true if the result was loaded from a prior execution
 */
@SuppressWarnings("PMD.CommentSize")
public record CoinHoldSyncResult<T>(T body, boolean isReplay) {
}
