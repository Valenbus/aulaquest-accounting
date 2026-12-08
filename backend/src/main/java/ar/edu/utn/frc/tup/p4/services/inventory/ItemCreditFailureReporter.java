package ar.edu.utn.frc.tup.p4.services.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;

/**
 * Tells Market that an {@code ITEM_CONFIRMED} could not be credited, so it cancels the
 * order and releases the hold instead of waiting for the confirmation deadline.
 */
@SuppressWarnings("PMD.CommentSize")
public interface ItemCreditFailureReporter {

    /**
     * Writes {@code ITEM_CREDIT_FAILED} to the outbox, with its audit line and metric, in a
     * transaction of its own: the credit that failed was already rolled back, or never started.
     * The incoming {@code eventId} is marked as processed in that same transaction, and the answer
     * is identified by it, so a redelivery of the same message is discarded without a second
     * answer and never credits the item (#521, MSG-05): Market already cancelled the order and
     * released its hold when it read the first answer.
     * @param eventId event id of the ITEM_CONFIRMED that failed
     * @param eventType event type of that message, registered with its event id
     * @param sourceService producer of that ITEM_CONFIRMED
     * @param confirmed payload received; it must carry student, course and order
     * @param reason why the item could not be credited
     */
    void report(String eventId, String eventType, String sourceService, ItemConfirmed confirmed,
                ItemCreditFailureReason reason);

    /**
     * Answers {@code ITEM_CREDIT_FAILED} with {@code TECHNICAL_FAILURE} for a message that ran
     * out of retries, in a transaction of its own. Nothing was credited, so Market can send it
     * again. If the order is already credited (this message or another) it does not answer.
     * The incoming {@code eventId} is not marked as processed.
     * @param eventId event id of the ITEM_CONFIRMED that ran out of retries
     * @param sourceService producer of that ITEM_CONFIRMED
     * @param confirmed payload received; it must carry student, course and order
     */
    void reportTechnicalFailure(String eventId, String sourceService, ItemConfirmed confirmed);
}
