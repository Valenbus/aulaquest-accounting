package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * Request body for synchronous coin hold confirmation:
 * {@code POST /holds/{holdId}/confirm}.
 *
 * @param requestId idempotency key, registered as processed_events.event_id
 * @param settlement optional settlement (AUCTION_WON or AUCTION_LOST)
 */
public record CoinHoldConfirmRequest(
        @NotNull @JsonProperty("request_id") UUID requestId,
        @JsonProperty("settlement") String settlement) {
}
