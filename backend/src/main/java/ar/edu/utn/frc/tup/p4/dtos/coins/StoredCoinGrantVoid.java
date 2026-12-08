package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * The answer of a void kept in processed_events, so a retry with the same void id answers it.
 * @param fingerprint cohort, grant and reason of the first request: a retry must match it
 * @param entry the answer of the first request
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record StoredCoinGrantVoid(String fingerprint, CoinGrantEntryResponse entry) {
}
