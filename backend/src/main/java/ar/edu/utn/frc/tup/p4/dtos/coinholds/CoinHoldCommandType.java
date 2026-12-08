package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.util.Arrays;
import java.util.Optional;

/** eventType values that Market publishes on accounting.events for Accounting. */
public enum CoinHoldCommandType {
    /** Reserve coins for a new order. */
    HOLD_CREATE_REQUESTED,
    /** Raise the total of an auction bid. */
    HOLD_INCREASE_REQUESTED,
    /** Debit the held coins for good. */
    HOLD_CONFIRM_REQUESTED,
    /** Return the held coins to the available balance. */
    HOLD_RELEASE_REQUESTED,
    /** Move the expiration of every PENDING hold of an order later. */
    HOLD_EXPIRY_EXTEND_REQUESTED;

    /**
     * Maps the eventType string of an incoming envelope, without guessing.
     * @param eventType raw value from the envelope
     * @return the command type, or empty when the value is not a hold command
     */
    public static Optional<CoinHoldCommandType> from(String eventType) {
        return Arrays.stream(values())
                .filter(type -> type.name().equals(eventType))
                .findFirst();
    }
}
