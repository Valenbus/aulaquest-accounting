package ar.edu.utn.frc.tup.p4.repositories.inventory;

import java.util.UUID;

/**
 * Orders whose revocation Accounting already answered without finding the item
 * ({@code revoked_orders}). Append-only: it offers no update and no delete.
 */
@SuppressWarnings("PMD.CommentSize")
public interface RevokedOrderRepository {

    /**
     * Records that the order of an account was revoked, unless it already is.
     * @param accountId account of the student
     * @param orderId order of Market
     * @param revokeReason reason Market gave, at most 64 characters
     * @param eventId eventId of the command that revoked it
     * @return true when this call inserted the row, false when the order was already recorded
     */
    boolean registerIfAbsent(UUID accountId, String orderId, String revokeReason, String eventId);

    /**
     * Tells whether the order of an account was revoked, with a locking read (FOR SHARE) that
     * sees the last committed row whatever the isolation of the transaction.
     * @param accountId account of the student
     * @param orderId order of Market
     * @return true when a revocation of that order was recorded
     */
    boolean isRevoked(UUID accountId, String orderId);
}
