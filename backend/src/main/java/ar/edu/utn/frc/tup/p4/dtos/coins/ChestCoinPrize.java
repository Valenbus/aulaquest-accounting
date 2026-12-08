package ar.edu.utn.frc.tup.p4.dtos.coins;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;

/**
 * Payload of Market's CHEST_REWARD_CREDIT (market.events, #419): the coins a chest bought in the
 * store gave. Unknown fields are ignored, so a field Market adds never sends a paid prize to the DLT.
 * @param studentId external student
 * @param courseCohortId external cohort of the account
 * @param orderId Market order of the chest, the same of its DIRECT_PURCHASE_DEBIT
 * @param amount coins to credit, a whole number from 1 to 999,999
 */
@SuppressWarnings("PMD.CommentSize") // Checkstyle asks for one @param per component
@JsonIgnoreProperties(ignoreUnknown = true)
public record ChestCoinPrize(String studentId, @JsonProperty("course_id") String courseCohortId,
                             String orderId, BigDecimal amount) {
}
