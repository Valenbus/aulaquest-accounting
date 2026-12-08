package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Already-parsed content of a {@code COIN_LEDGER_REVERSAL_REQUESTED}
 * command; transport-agnostic, never reads JSON or Kafka headers.
 * @param eventId envelope identifier, for idempotency and correlation
 * @param producer envelope producer, recorded for idempotency only
 * @param ledgerEntryId original entry to reverse
 * @param expectedAmount optional magnitude of the original; null skips it
 * @param description mandatory audit reason
 * @param actorId administrator requesting the reversal
 * @param actorRole raw role, validated against {@link ActorRole} before use
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record CoinLedgerReversalRequest(String eventId, String producer, UUID ledgerEntryId,
                                        BigDecimal expectedAmount, String description, UUID actorId,
                                        String actorRole) {
}
