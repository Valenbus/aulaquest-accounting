package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;

import java.util.UUID;

/**
 * Read side of coin holds. Lets Market reconcile an order when it suspects a
 * hold event was lost (the events stay the normal channel), and shows a
 * student's PENDING holds to the student or to an administrator.
 */
public interface CoinHoldQueryService {

    /**
     * Reads the current state of one hold, in any status, without locking it.
     * @param holdId hold identifier
     * @return its order, amount, state, expiration and release reason
     * @throws ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException
     *         when no hold has that identifier
     */
    CoinHoldStatusResponse getHold(UUID holdId);

    /**
     * Reads the hold of an order of one student and cohort, in any status (#434).
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @param orderId Market order
     * @return the same view as getHold; HoldNotFoundException when missing
     */
    CoinHoldStatusResponse getHoldByOrder(String studentId, String courseCohortId, String orderId);

    /**
     * Reads the authenticated student's PENDING holds in a cohort. The student
     * comes from the verified identity, never from a parameter.
     * @param courseCohortId external cohort identifier
     * @return the holds, soonest expiration first; no account yet: provisioning 404
     */
    ActiveCoinHoldsResponse getMyActiveHolds(String courseCohortId);

    /**
     * Reads one student's PENDING holds in a cohort, for an administrator.
     * Leaves one line in the accounting.audit log.
     * @param studentId external student identifier
     * @param courseCohortId external cohort identifier
     * @return the holds, soonest expiration first; no account: a 404
     */
    ActiveCoinHoldsResponse getActiveHolds(String studentId, String courseCohortId);
}
