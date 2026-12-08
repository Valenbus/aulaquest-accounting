package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Payload of HOLD_CONFIRMED, with the fields of the published contract with Market.
 * Carries no ledger entry id: Market has no operation that receives it.
 * @param correlationId eventId of the command that confirmed the hold
 * @param holdId confirmed hold
 * @param studentId external student identifier
 * @param courseId external course identifier
 * @param orderId Market order
 * @param amount coins debited, taken from the persisted hold
 * @param orderType kind of order, taken from the persisted hold
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldConfirmedPayload(String correlationId, UUID holdId, String studentId, String courseId,
                                   String orderId, BigDecimal amount, HoldOrderType orderType) {
}
