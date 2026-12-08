package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Payload of COLLECTIVE_PURCHASE_CONFIRMED, the positive reply of a collective charge.
 *
 * <p>Market correlates it by {@code correlationId} and resolves the goal by {@code orderId}.
 * {@code holdIds} repeats what was charged so Market can close every contribution without a
 * second query, and {@code totalAmount} is what actually reached the ledgers, which always
 * equals the expected total of the command: a mismatch is a rejection, never a partial
 * charge. Both names are the ones Market's reader declares.</p>
 *
 * <p>No {@code @JsonProperty} here beyond the cohort: the common mapper turns every name
 * into snake_case ({@code correlation_id}, {@code hold_ids}), and only
 * {@code courseCohortId} needs one, because its wire name does not derive from the Java name.</p>
 *
 * @param correlationId eventId of the command that is being answered
 * @param orderId goal reference shared by every charged contribution
 * @param courseCohortId cohort of the goal, published as course_id
 * @param settlement whether the goal was reached or forfeited
 * @param holdIds holds that moved from PENDING to COMMITTED, in the order they were charged
 * @param totalAmount sum debited across every contributor
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record CollectivePurchaseConfirmedPayload(String correlationId, String orderId,
                                                 @JsonProperty("course_id") String courseCohortId,
                                                 CollectiveSettlement settlement, List<UUID> holdIds,
                                                 BigDecimal totalAmount) {

    /**
     * Keeps the charged list immutable once the reply is built.
     * @param correlationId eventId of the command that is being answered
     * @param orderId goal reference shared by every charged contribution
     * @param courseCohortId cohort of the goal
     * @param settlement whether the goal was reached or forfeited
     * @param holdIds holds that moved from PENDING to COMMITTED
     * @param totalAmount sum debited across every contributor
     */
    public CollectivePurchaseConfirmedPayload {
        Objects.requireNonNull(correlationId, "correlationId");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(courseCohortId, "courseCohortId");
        Objects.requireNonNull(settlement, "settlement");
        Objects.requireNonNull(totalAmount, "totalAmount");
        holdIds = List.copyOf(Objects.requireNonNull(holdIds, "holdIds"));
    }
}
