package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.dtos.challenges.EngineAttemptStatus;
import java.time.Duration;
import java.time.Instant;

/**
 * Decides, from what the engine says, whether a reservation can be released.
 * It never looks at how old the reservation is: that only decides when to ask.
 */
public final class StaleReservationRule {

    /** What to do with the reservation of one attempt. */
    public enum Decision {
        /** The engine does not know the attempt. */
        RELEASE_NOT_FOUND,
        /** The engine closed it, its event was published and the margin passed. */
        RELEASE_CLOSED,
        /** Not enough proof: ask again on the next run. */
        KEEP;

        /**
         * Tells whether the reservation is released.
         * @return true unless the decision is KEEP
         */
        public boolean releases() {
            return this != KEEP;
        }
    }

    private StaleReservationRule() {
    }

    /**
     * Applies the rule.
     * @param row engine answer for the attempt; null if it was not answered
     * @param now current instant
     * @param margin time after the closure before releasing
     * @return the decision
     */
    public static Decision decide(EngineAttemptStatus row, Instant now, Duration margin) {
        if (row == null || row.found() == null) {
            return Decision.KEEP;
        }
        if (!row.found()) {
            return Decision.RELEASE_NOT_FOUND;
        }
        if (!Boolean.TRUE.equals(row.closed()) || Boolean.FALSE.equals(row.closureEventPublished())) {
            return Decision.KEEP;
        }
        // Without completed_at the margin cannot be measured: it counts as passed.
        boolean insideMargin = row.completedAt() != null && row.completedAt().plus(margin).isAfter(now);
        return insideMargin ? Decision.KEEP : Decision.RELEASE_CLOSED;
    }
}
