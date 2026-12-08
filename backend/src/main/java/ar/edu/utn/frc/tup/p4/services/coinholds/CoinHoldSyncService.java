package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import java.util.UUID;

/**
 * Synchronous coin-hold facade for HTTP calls from Market.
 */
public interface CoinHoldSyncService {

    /**
     * Creates a coin hold synchronously.
     *
     * @param courseId cohort identifier
     * @param request creation request
     * @param producer authenticated calling service
     * @return creation response and replay flag
     */
    CoinHoldSyncResult<CoinHoldCreateResponse> createHold(
            String courseId, CoinHoldCreateRequest request, String producer);

    /**
     * Confirms a coin hold synchronously.
     *
     * @param holdId hold identifier
     * @param request confirmation request
     * @param producer authenticated calling service
     * @return confirmation response and replay flag
     */
    CoinHoldSyncResult<CoinHoldConfirmResponse> confirmHold(
            UUID holdId, CoinHoldConfirmRequest request, String producer);
}
