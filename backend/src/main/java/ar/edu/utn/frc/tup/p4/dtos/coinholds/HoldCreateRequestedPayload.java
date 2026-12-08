package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;

/**
 * Payload of HOLD_CREATE_REQUESTED exactly as Market sends it, before any validation.
 * Enum values travel as text so an unknown one becomes a clean rejection, not a parse failure.
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order, a UUID per the coin_holds model
 * @param orderType DIRECT_PURCHASE, AUCTION_BID or COLLECTIVE_PURCHASE
 * @param amount coins to hold
 * @param ttlSeconds hold lifetime; ignored for DIRECT_PURCHASE, required otherwise
 * @param offerId optional Market offer sold with the hold, kept opaque (#434)
 * @param creditsQuantity optional units sold with the hold (AI credits), kept opaque (#434);
 *        a raw node so 1.5 or "50" is rejected instead of truncated or coerced
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record HoldCreateRequestedPayload(String studentId, String courseId, String orderId,
                                         String orderType, BigDecimal amount, Long ttlSeconds,
                                         String offerId, JsonNode creditsQuantity) {
}
