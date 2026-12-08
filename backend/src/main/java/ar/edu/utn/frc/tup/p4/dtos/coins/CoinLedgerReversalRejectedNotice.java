package ar.edu.utn.frc.tup.p4.dtos.coins;

import java.util.UUID;

/**
 * Rejection reply, published as COIN_LEDGER_REVERSAL_REJECTED and saved as
 * the result_payload of the request (names pending with BackOffice and Tema 11).
 * @param correlationId eventId of the original request
 * @param ledgerEntryId original entry the request tried to reverse
 * @param reason typed rejection reason
 * @param message fixed text of the reason, with no ids or amounts
 */
public record CoinLedgerReversalRejectedNotice(String correlationId, UUID ledgerEntryId,
                                               CoinLedgerReversalRejectionReason reason, String message) {
}
