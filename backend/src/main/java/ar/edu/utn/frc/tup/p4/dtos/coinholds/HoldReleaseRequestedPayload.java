package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Payload of HOLD_RELEASE_REQUESTED exactly as Market sends it, before any validation.
 * @param holdId hold to release
 * @param releaseReason AUCTION_LOST, AUCTION_CANCELLED or PURCHASE_NOT_COMPLETED
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record HoldReleaseRequestedPayload(String holdId, String releaseReason) {
}
