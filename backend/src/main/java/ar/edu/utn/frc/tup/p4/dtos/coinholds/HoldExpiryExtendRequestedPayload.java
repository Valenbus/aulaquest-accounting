package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Payload of HOLD_EXPIRY_EXTEND_REQUESTED exactly as Market sends it, before any validation.
 * The date stays as text so a malformed one is answered for its order, not for the event.
 * @param orderId Market order whose holds are extended
 * @param courseId course of the order
 * @param newExpiresAt new expiration, ISO-8601 UTC
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record HoldExpiryExtendRequestedPayload(String orderId, String courseId, String newExpiresAt) {
}
