package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Success response to a reversal request. Written to the outbox as
 * COIN_LEDGER_REVERSAL_COMPLETED and saved as the command's result_payload (names still to be
 * confirmed with BackOffice and Tema 11).
 * @param correlationId eventId of the original request
 * @param ledgerEntryId original entry that was reversed
 * @param reversalEntryId newly persisted compensating entry
 * @param studentId external student identifier
 * @param courseId external course (cohort) identifier, named like in every other payload
 * @param amount signed compensating amount
 * @param totalBalance account balance after the reversal
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record CoinLedgerReversalCompletedNotice(String correlationId, UUID ledgerEntryId, UUID reversalEntryId,
                                                String studentId, String courseId, BigDecimal amount,
                                                BigDecimal totalBalance) {
}
