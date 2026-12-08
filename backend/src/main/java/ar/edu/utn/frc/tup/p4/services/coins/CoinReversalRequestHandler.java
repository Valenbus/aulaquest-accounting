package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRequest;

/**
 * Transport-agnostic handler of {@code COIN_LEDGER_REVERSAL_REQUESTED}. It
 * registers idempotency, delegates to
 * {@link LedgerReversalService#reverseTransaction} and always answers the
 * request ({@code COIN_LEDGER_REVERSAL_COMPLETED} or {@code _REJECTED}) in the
 * outbox. It opens its own transactions: call it without one open, or it fails
 * fast with an {@code IllegalTransactionStateException} before writing anything.
 */
public interface CoinReversalRequestHandler {

    /**
     * Handles one reversal request exactly once per {@code eventId}.
     * A redelivery of an already-registered {@code eventId} never runs the
     * reversal again: the saved response is resent, with the same eventId.
     * A request without {@code ledgerEntryId} is malformed: it throws
     * {@code MalformedInboundEventException} (DLT, no retries).
     * @param request already-parsed command content
     */
    void handle(CoinLedgerReversalRequest request);
}
