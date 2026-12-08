package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.challenges.StrictIntegerDeserializer;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import tools.jackson.databind.annotation.JsonDeserialize;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Request body for synchronous coin hold creation:
 * {@code POST /courses/{courseId}/coin-holds}.
 *
 * @param requestId idempotency key, registered as processed_events.event_id
 * @param studentId external student identifier
 * @param orderId Market order identifier
 * @param orderType only DIRECT_PURCHASE is accepted over HTTP
 * @param amount coins to hold, as in HOLD_CREATE_REQUESTED: a decimal that the hold
 *               validates (positive, at most 2 decimals, within DECIMAL(12,2)), so a
 *               fraction is never truncated and a bad amount is INVALID_AMOUNT
 * @param offerId optional Market offer identifier
 * @param creditsQuantity optional units sold; only a JSON integer literal, as in Kafka,
 *                        so a decimal or a text is a 400 instead of being truncated
 */
@SuppressWarnings("PMD.CommentSize")
public record CoinHoldCreateRequest(
        @NotNull @JsonProperty("request_id") UUID requestId,
        @NotBlank @JsonProperty("student_id") String studentId,
        @NotNull @JsonProperty("order_id") UUID orderId,
        @NotBlank @JsonProperty("order_type") String orderType,
        @NotNull @JsonProperty("amount") BigDecimal amount,
        @JsonProperty("offer_id") String offerId,
        @JsonProperty("credits_quantity")
        @JsonDeserialize(using = StrictIntegerDeserializer.class) Integer creditsQuantity) {
}
