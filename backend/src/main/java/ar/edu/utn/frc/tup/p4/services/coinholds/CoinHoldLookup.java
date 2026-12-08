package ar.edu.utn.frc.tup.p4.services.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;

import java.util.Optional;
import java.util.UUID;

/**
 * Reads a coin hold for other domains (coins, inventory), without any flag: the
 * same availability as its repository. Never locks and never writes (#519,
 * ARQ-02).
 */
public interface CoinHoldLookup {

    /**
     * The hold with that id.
     * @param holdId hold id
     * @return the hold, if it exists
     */
    Optional<CoinHoldEntity> findHold(UUID holdId);

    /**
     * The hold of one order of an account.
     * @param accountId account
     * @param orderId Market order id
     * @return the hold, if it exists
     */
    Optional<CoinHoldEntity> findHoldOfOrder(UUID accountId, String orderId);
}
