package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * What processed_events keeps of one operation, to answer a retry without running it again.
 * @param fingerprint identifies what was asked, see {@link CoinGrantCommand#fingerprint()}
 * @param response the answer of the first run
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record StoredCoinGrant(String fingerprint, CoinGrantResponse response) {
}
