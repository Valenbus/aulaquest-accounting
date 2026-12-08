package ar.edu.utn.frc.tup.p4.exceptions.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;

import java.util.Objects;
import java.util.UUID;

/**
 * The operation does not apply to the order type of the hold: only auction bids and
 * collective goal contributions can be increased, and a collective goal contribution
 * is not confirmed on its own.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public final class InvalidHoldOrderTypeException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Hold that rejected the operation. */
    private final UUID holdId;

    /** Order type of that hold. */
    private final HoldOrderType orderType;

    /**
     * Creates the error for an operation that the order type does not allow.
     * @param rejectingHoldId hold that rejected the operation
     * @param foundOrderType order type of that hold
     */
    public InvalidHoldOrderTypeException(UUID rejectingHoldId, HoldOrderType foundOrderType) {
        super("The operation is not allowed for a " + foundOrderType + " hold");
        this.holdId = Objects.requireNonNull(rejectingHoldId, "holdId");
        this.orderType = Objects.requireNonNull(foundOrderType, "orderType");
    }

    /**
     * Creates the error when an invalid order type is received for hold creation.
     * @param message description of the rejection
     */
    public InvalidHoldOrderTypeException(String message) {
        super(message);
        this.holdId = null;
        this.orderType = null;
    }

    /**
     * Creates the error when an invalid order type is received with cause.
     * @param message description of the rejection
     * @param cause underlying exception
     */
    public InvalidHoldOrderTypeException(String message, Throwable cause) {
        super(message, cause);
        this.holdId = null;
        this.orderType = null;
    }

    /** @return hold that rejected the operation */
    public UUID getHoldId() {
        return holdId;
    }

    /** @return order type of that hold */
    public HoldOrderType getOrderType() {
        return orderType;
    }
}
