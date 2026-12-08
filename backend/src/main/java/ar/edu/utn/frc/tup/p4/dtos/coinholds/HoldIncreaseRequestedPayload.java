package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;

/**
 * Payload of HOLD_INCREASE_REQUESTED exactly as Market sends it, before any validation.
 * @param holdId hold to increase
 * @param newTotalAmount new total of the bid, not a delta
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record HoldIncreaseRequestedPayload(String holdId, BigDecimal newTotalAmount) {
}
