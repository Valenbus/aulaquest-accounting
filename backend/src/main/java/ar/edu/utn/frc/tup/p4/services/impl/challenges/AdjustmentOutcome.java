package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.ChallengeLifeOutcomeSnapshot;
import java.math.BigDecimal;

/**
 * What the rectification of a settled attempt wrote, for the answer to Motor.
 * @param coinsDelta coins written to the ledger, with sign; zero if nothing
 *     moved
 * @param coinsTotal coins credited to the attempt after the adjustment
 * @param lifeDelta effective change of currentLives; zero if nothing moved
 * @param chargesDelta -1 if a charge of the shield was spent, +1 if it came
 *     back, 0 otherwise; it is kept for the audit line and never goes to Motor
 * @param lifeOutcome authoritative snapshot of the attempt's life outcome after
 *     the rectification
 */
// Checkstyle requires one @param per argument, which exceeds PMD's default comment size.
@SuppressWarnings("PMD.CommentSize")
record AdjustmentOutcome(
        BigDecimal coinsDelta,
        BigDecimal coinsTotal,
        int lifeDelta,
        int chargesDelta,
        ChallengeLifeOutcomeSnapshot lifeOutcome) {

    /**
     * Convenience constructor when no snapshot is attached.
     * @param coins coins written to the ledger
     * @param total coins credited after the adjustment
     * @param life effective change of currentLives
     * @param charges shield charge delta
     */
    AdjustmentOutcome(BigDecimal coins, BigDecimal total, int life, int charges) {
        this(coins, total, life, charges, null);
    }
}
