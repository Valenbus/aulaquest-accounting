package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.time.Instant;
import java.util.Objects;

/**
 * Validated HOLD_EXPIRY_EXTEND_REQUESTED. It acts on every PENDING hold of an order,
 * not on one hold, so it is not a HoldCommand: its reply lists holds.
 * @param courseId course of the order
 * @param orderId Market order, already checked to have UUID format
 * @param newExpiresAt new expiration, not yet checked to be in the future
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldExpiryExtendCommand(String courseId, String orderId, Instant newExpiresAt) {

    /** Rejects missing fields: the parser fills all of them. */
    public HoldExpiryExtendCommand {
        Objects.requireNonNull(courseId, "courseId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(newExpiresAt, "newExpiresAt");
    }
}
