package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Payload of HOLD_INCREASED. The model names the event but not its fields: this shape
 * mirrors HOLD_CREATED; Market confirmed it in tpi-market#200 (2026-10-18). expiresAt and
 * updatedAt are optional in the AsyncAPI.
 * @param correlationId eventId of the command that raised the bid
 * @param holdId increased hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order
 * @param orderType AUCTION_BID or COLLECTIVE_PURCHASE
 * @param amount new total held
 * @param status always PENDING
 * @param expiresAt unchanged expiration instant
 * @param updatedAt instant of the increase
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record HoldIncreasedPayload(String correlationId, UUID holdId, String studentId, String courseId,
                                   String orderId, HoldOrderType orderType, BigDecimal amount, HoldStatus status,
                                   Instant expiresAt, Instant updatedAt) {
}
