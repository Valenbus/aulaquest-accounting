package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Payload of HOLD_RELEASED, with the fields of the published contract with Market.
 * @param correlationId eventId of the command that released the hold; null when Accounting
 *        released it on its own (account deactivation)
 * @param holdId released hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order
 * @param orderType kind of order
 * @param amount coins returned, after every increase
 * @param status always RELEASED
 * @param releaseReason reason received from Market, or ACCOUNT_DEACTIVATED
 * @param releasedAt instant of the release
 */
@SuppressWarnings("PMD.CommentSize") // one @param per contract field
public record HoldReleasedPayload(String correlationId, UUID holdId, String studentId, String courseId,
                                  String orderId, HoldOrderType orderType, BigDecimal amount, HoldStatus status,
                                  HoldReleaseReason releaseReason, Instant releasedAt) {
}
