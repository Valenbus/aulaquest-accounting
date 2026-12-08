package ar.edu.utn.frc.tup.p4.dtos.coinholds;

/**
 * Payload of HOLD_REJECTED, with the fields of the published contract with Market.
 * The command failed and the hold, if any, did not change.
 * @param correlationId eventId of the rejected command
 * @param holdId hold of the command, null for a rejected creation or a malformed holdId
 * @param reason generic error code shared by the five commands
 * @param message human-readable detail
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public record HoldRejectedPayload(String correlationId, String holdId, HoldRejectionReason reason, String message) {
}
