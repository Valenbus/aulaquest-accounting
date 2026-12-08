package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import com.fasterxml.jackson.annotation.JsonProperty;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Response body for synchronous coin hold confirmation.
 *
 * @param holdId hold identifier
 * @param orderId Market order identifier
 * @param orderType kind of order
 * @param status hold status (COMMITTED)
 * @param amount coins debited
 * @param studentId external student identifier
 * @param courseId external cohort identifier
 */
@SuppressWarnings("PMD.CommentSize")
public record CoinHoldConfirmResponse(
        @JsonProperty("hold_id") UUID holdId,
        @JsonProperty("order_id") String orderId,
        @JsonProperty("order_type") HoldOrderType orderType,
        HoldStatus status,
        BigDecimal amount,
        @JsonProperty("student_id") String studentId,
        @JsonProperty("course_id") String courseId) {
}
