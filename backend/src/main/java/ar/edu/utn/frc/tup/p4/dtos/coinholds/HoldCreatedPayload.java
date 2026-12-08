package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Payload of HOLD_CREATED, with the fields of the published contract with Market.
 * @param correlationId eventId of the command that created the hold
 * @param holdId new hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order
 * @param orderType kind of order
 * @param amount coins held
 * @param status always PENDING
 * @param expiresAt instant after which the hold expires
 * @param createdAt creation instant
 * @param updatedAt last update instant
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record HoldCreatedPayload(String correlationId, UUID holdId, String studentId, String courseId,
                                 String orderId, HoldOrderType orderType, BigDecimal amount, HoldStatus status,
                                 Instant expiresAt, Instant createdAt, Instant updatedAt) {
}
