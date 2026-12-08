package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.List;

/**
 * Raw payload of COLLECTIVE_PURCHASE_CONFIRM_REQUESTED, as Market publishes it.
 *
 * <p>Read before any validation, so the ids and the settlement arrive as text and a wrong value
 * becomes a rejection instead of an unreadable payload. Extra fields are ignored, like in the
 * other hold commands: Market may add fields of its own without breaking the read.</p>
 *
 * <p>Only {@code courseCohortId} carries a {@code @JsonProperty}, because {@code course_id} does
 * not derive from the Java name; the common mapper turns the rest into snake_case.</p>
 *
 * @param orderId goal reference shared by every contribution, the goal_ref of Market
 * @param courseCohortId cohort of the goal, received as course_id
 * @param expectedHoldIds holds Market expects to charge
 * @param expectedTotalAmount sum Market expects to charge
 * @param settlement GOAL_REACHED or GOAL_FORFEITED, mandatory and without a default
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@JsonIgnoreProperties(ignoreUnknown = true)
public record CollectivePurchaseConfirmRequestedPayload(String orderId,
                                                        @JsonProperty("course_id") String courseCohortId,
                                                        List<String> expectedHoldIds,
                                                        BigDecimal expectedTotalAmount, String settlement) {
}
