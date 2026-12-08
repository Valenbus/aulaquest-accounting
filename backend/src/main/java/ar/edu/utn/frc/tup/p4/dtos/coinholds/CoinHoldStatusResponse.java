package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * State of one coin hold for a service: Market reconciles an order with it, and
 * LLM checks that a hold backs an AI credits purchase (#434). It carries who the
 * hold belongs to (organization, student, cohort) and what Market sold with it,
 * never the internal account id.
 * @param holdId hold identifier
 * @param orderId Market order backed by the hold
 * @param orderType DIRECT_PURCHASE, AUCTION_BID or COLLECTIVE_PURCHASE
 * @param amount coins held
 * @param status PENDING, COMMITTED or RELEASED
 * @param expiresAt when the reservation expires, in UTC
 * @param releaseReason why it was released; null unless RELEASED
 * @param organizationId organization of the account that owns the hold
 * @param studentId external student identifier
 * @param courseId external cohort identifier
 * @param offerId Market offer sold with the hold, opaque; null when Market did not send it
 * @param creditsQuantity units sold with the hold, opaque; null when Market did not send it
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record CoinHoldStatusResponse(
        @JsonProperty("hold_id") UUID holdId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("order_type") HoldOrderType orderType,
        BigDecimal amount,
        HoldStatus status,
        @JsonProperty("expires_at") Instant expiresAt,
        @JsonProperty("release_reason") HoldReleaseReason releaseReason,
        @JsonProperty("organization_id") String organizationId,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_id") String courseId,
        @JsonProperty("offer_id") String offerId,
        @JsonProperty("credits_quantity") Integer creditsQuantity) {
}
