package ar.edu.utn.frc.tup.p4.services.coins;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * Read only view of what an attempt did to the coins of an account. It has
 * no flag of the writers and takes no lock: it joins the caller's transaction.
 */
public interface ChallengeCoinsQueryService {

    /**
     * Sums the credit and adjustments of the attempt plus their reversals.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return the signed sum, zero when the attempt moved nothing
     */
    BigDecimal sumNetAmount(UUID accountId, String challengeId);

    /**
     * Tells whether any credit or adjustment of the attempt was reversed.
     * @param accountId account of the attempt
     * @param challengeId attempt identifier (the id_attempt of Motor)
     * @return true if at least one entry has a COINS_REVERSAL
     */
    boolean hasReversal(UUID accountId, String challengeId);
}
