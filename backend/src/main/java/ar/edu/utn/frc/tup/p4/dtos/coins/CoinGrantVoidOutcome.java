package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * What a void answers and whether it comes from an earlier request with the same void id.
 * @param entry the grant, marked as voided
 * @param replayed true when an earlier request already voided it
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantVoidOutcome(CoinGrantEntryResponse entry, boolean replayed) {
}
