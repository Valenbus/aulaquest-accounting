package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Payload of HOLD_CONFIRM_REQUESTED exactly as Market sends it, before any validation.
 * Carries no amount nor order type: both are read from the persisted hold, and any
 * extra field Market adds is ignored on purpose.
 * @param holdId hold to confirm
 * @param settlement optional AUCTION_WON or AUCTION_LOST, only for an auction bid (#453)
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record HoldConfirmRequestedPayload(String holdId, String settlement) {
}
