package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * One PENDING coin hold of a student; no account or student id.
 * @param holdId hold identifier
 * @param orderId Market order backed by the hold
 * @param orderType DIRECT_PURCHASE, AUCTION_BID or COLLECTIVE_PURCHASE
 * @param amount coins held
 * @param expiresAt when the reservation expires, in UTC
 */
public record ActiveCoinHoldView(
        @JsonProperty("hold_id") UUID holdId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("order_type") HoldOrderType orderType,
        BigDecimal amount,
        @JsonProperty("expires_at") Instant expiresAt) {
}
