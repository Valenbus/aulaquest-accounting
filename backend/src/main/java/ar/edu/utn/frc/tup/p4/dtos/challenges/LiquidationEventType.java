package ar.edu.utn.frc.tup.p4.dtos.challenges;

/**
 * eventType values that the liquidation of a Motor closure publishes on accounting.events. They
 * travel as a String in the JSON: use {@link #name()} when building a message.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public enum LiquidationEventType {
    /** The closure was processed without a rejection, even when nothing changed. */
    LIQUIDATION_APPLIED,
    /** The closure was refused for a business reason; nothing changed. */
    LIQUIDATION_REJECTED,
    /** The reversal of a settled attempt was applied. */
    LIQUIDATION_REVERSED,
    /** The reversal of a settled attempt was refused for a business reason; nothing changed. */
    LIQUIDATION_REVERSAL_REJECTED,
    /** The rectification of the result of a settled attempt was applied, also with no movement. */
    LIQUIDATION_ADJUSTED,
    /** The rectification of the result of a settled attempt was refused; nothing changed. */
    LIQUIDATION_ADJUSTMENT_REJECTED
}
