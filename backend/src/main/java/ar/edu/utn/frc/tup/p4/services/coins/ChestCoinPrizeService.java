package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrize;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestCoinPrizeRejectionReason;
import java.math.BigDecimal;

/**
 * Credits the coins a chest bought in Market's store gave (#419, CHEST_REWARD_CREDIT in
 * market.events). Market does not wait for an answer: a rejection is returned, never thrown, and
 * the listener sends the message to the DLT.
 */
@SuppressWarnings("PMD.CommentSize") // one @param per argument and per component
public interface ChestCoinPrizeService {

    /**
     * Credits the prize once per event and once per account and order.
     * @param eventId event_id of the envelope
     * @param eventType event_type of the envelope
     * @param producer producer of the envelope, the audit actor
     * @param prize the prize as Market sent it
     * @param amount the prize amount, already checked to be a whole number in range
     * @return what happened
     */
    Result credit(String eventId, String eventType, String producer, ChestCoinPrize prize, BigDecimal amount);

    /** How one prize ended. */
    enum Outcome {
        /** The prize was credited and its BALANCE_CREDITED written. */
        APPLIED,
        /** The order had a prize already (another event_id): nothing written. */
        ALREADY_APPLIED,
        /** The same event_id was processed before: discarded. */
        DUPLICATE,
        /** A business rule refused it: nothing written, the event_id stays free. */
        REJECTED
    }

    /**
     * Result of one prize.
     * @param outcome what happened
     * @param reason why it was refused; null unless the outcome is REJECTED
     */
    record Result(Outcome outcome, ChestCoinPrizeRejectionReason reason) {

        /**
         * A result that is not a rejection.
         * @param outcome what happened
         * @return the result, without reason
         */
        public static Result of(Outcome outcome) {
            return new Result(outcome, null);
        }

        /**
         * A rejection.
         * @param reason why it was refused
         * @return the result
         */
        public static Result rejected(ChestCoinPrizeRejectionReason reason) {
            return new Result(Outcome.REJECTED, reason);
        }
    }
}
