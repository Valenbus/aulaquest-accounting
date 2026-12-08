package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;

import java.time.Instant;
import java.util.List;

/**
 * Extends the expiration of every PENDING hold of an order, for an auction or a
 * collective goal whose close was extended. Joins the caller's writable transaction
 * (MANDATORY). Locks are taken account first, hold second, accounts in id order.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public interface HoldExpiryExtensionService {

    /**
     * Moves the expiration of the PENDING holds of a course order to newExpiresAt.
     * Never shortens: if it is before the expiration of any hold, nothing changes.
     * Holds already due, and holds of other courses, are left out.
     * @param courseId course of the order
     * @param orderId Market order shared by the holds
     * @param newExpiresAt new expiration, in the future
     * @return the extended holds, in identifier order; empty when there is none
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException
     *         when newExpiresAt is missing, already past, or would shorten a hold
     */
    List<CoinHoldEntity> extendExpiry(String courseId, String orderId, Instant newExpiresAt);
}
