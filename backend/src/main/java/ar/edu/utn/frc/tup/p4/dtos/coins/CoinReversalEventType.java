package ar.edu.utn.frc.tup.p4.dtos.coins;

/**
 * eventType values of the coins reversal exchange on accounting.events. They travel as a String
 * in the JSON: use {@link #name()} when building a message.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum CoinReversalEventType {
    /** BackOffice asks to reverse a coins ledger entry (inbound command). */
    COIN_LEDGER_REVERSAL_REQUESTED,
    /** The reversal was applied (reply, correlationId = the request's eventId). */
    COIN_LEDGER_REVERSAL_COMPLETED,
    /** The reversal was refused; nothing changed except the saved rejection (reply). */
    COIN_LEDGER_REVERSAL_REJECTED
}
