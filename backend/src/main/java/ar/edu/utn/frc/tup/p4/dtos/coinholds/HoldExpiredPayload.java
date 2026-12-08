package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Payload of HOLD_EXPIRED. No correlationId: nobody requested it.
 * @param holdId expired hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order
 * @param orderType kind of order
 * @param amount coins returned, after every increase
 * @param status always RELEASED
 * @param releaseReason always TTL_EXPIRED
 * @param expiresAt instant the hold was due to expire (UTC)
 * @param expiredAt instant the expiration job actually released it (UTC)
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record HoldExpiredPayload(UUID holdId, String studentId, String courseId, String orderId,
                                 HoldOrderType orderType, BigDecimal amount, HoldStatus status,
                                 HoldReleaseReason releaseReason, Instant expiresAt, Instant expiredAt) {
}
