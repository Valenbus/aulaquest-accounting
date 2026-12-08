package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemConfirmed;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemCreditFailureReason;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.BoostEffect;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderItemMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.OrderRevokedException;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemConfirmedHandler;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemCreditFailureReporter;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Service;

import java.util.Arrays;
import java.util.Optional;

/**
 * Answers Market when an {@code ITEM_CONFIRMED} cannot be credited, instead of leaving the order
 * waiting or sending the message to the DLT. It wraps {@link ItemConfirmedHandlerImpl}, which stays
 * as it is: this class is not transactional, so the credit attempt rolls back on its own and the
 * answer is written afterwards in a transaction of its own.
 *
 * <p>Only a business failure is answered: an account that does not exist or is inactive, an
 * item the inventory cannot store, and an order that Market already revoked (the credit
 * transaction finds it with the account locked and the item is not credited). Anything else (the database is down, for example) goes up as
 * before, so Kafka retries it. A message without student, course or order cannot be answered and
 * goes through unchanged.
 */
@SuppressWarnings("PMD.CommentSize")
@Service
@Primary
@ConditionalOnProperty(name = "app.inventory.writer.enabled", havingValue = "true", matchIfMissing = false)
public final class ItemCreditFailureReportingHandler implements ItemConfirmedHandler {

    /** Longest item name the inventory stores ({@code inventory_items.item_name}). */
    static final int NAME_MAX_LENGTH = 50;
    /** Longest type or effect the inventory stores ({@code item_type}, {@code item_effect}). */
    static final int ATTRIBUTE_MAX_LENGTH = 50;
    /** Longest catalog item id the inventory stores ({@code catalog_item_id}). */
    static final int IDENTIFIER_MAX_LENGTH = 36;

    /** The handler that credits the item. */
    private final ItemConfirmedHandler delegate;
    /** Writes the answer. */
    private final ItemCreditFailureReporter reporter;

    /**
     * Wraps the handler that credits the item.
     * @param wrapped the real handler, not this one
     * @param failureReporter writes ITEM_CREDIT_FAILED
     */
    public ItemCreditFailureReportingHandler(
            @Qualifier("itemConfirmedHandlerImpl") ItemConfirmedHandler wrapped,
            ItemCreditFailureReporter failureReporter) {
        this.delegate = wrapped;
        this.reporter = failureReporter;
    }

    @Override
    public void handle(String eventId, String eventType, String sourceService, ItemConfirmed confirmed) {
        if (!canBeAnswered(confirmed)) {
            delegate.handle(eventId, eventType, sourceService, confirmed);
            return;
        }
        Optional<ItemCreditFailureReason> unusable = unusableItem(confirmed);
        if (unusable.isPresent()) {
            reporter.report(eventId, eventType, sourceService, confirmed, unusable.get());
            return;
        }
        try {
            delegate.handle(eventId, eventType, sourceService, confirmed);
        } catch (AccountNotFoundException missing) {
            reporter.report(eventId, eventType, sourceService, confirmed, ItemCreditFailureReason.ACCOUNT_NOT_FOUND);
        } catch (AccountInactiveException inactive) {
            reporter.report(eventId, eventType, sourceService, confirmed, ItemCreditFailureReason.ACCOUNT_INACTIVE);
        } catch (OrderRevokedException revoked) {
            reporter.report(eventId, eventType, sourceService, confirmed, ItemCreditFailureReason.ORDER_REVOKED);
        } catch (OrderItemMismatchException mismatch) {
            reporter.report(eventId, eventType, sourceService, confirmed,
                    ItemCreditFailureReason.ORDER_ITEM_MISMATCH);
        }
    }

    /**
     * Market finds its order by student, course and order: without them there is nobody to answer.
     * @param confirmed the incoming message
     * @return true when the message names who to answer
     */
    private static boolean canBeAnswered(ItemConfirmed confirmed) {
        return !isBlank(confirmed.studentId()) && !isBlank(confirmed.courseCohortId())
                && !isBlank(confirmed.orderId());
    }

    // Two modes (tpi-accounting#447). With charges: max_charges above zero and no duration.
    // Time based: no max_charges and a valid duration, only for a boost with a factor; its
    // consumption_rule is ignored. Anything else, both modes included, is INVALID_ITEM.
    private static Optional<ItemCreditFailureReason> unusableItem(ItemConfirmed confirmed) {
        boolean storable = confirmed.maxCharges() == null
                ? storableTimeBased(confirmed) : storableWithCharges(confirmed);
        return storable ? Optional.empty() : Optional.of(ItemCreditFailureReason.INVALID_ITEM);
    }

    private static boolean storableWithCharges(ItemConfirmed confirmed) {
        return confirmed.maxCharges() > 0
                && !confirmed.durationPresent()
                && confirmed.consumptionRuleKnown()
                && confirmed.multiplierValid()
                && commonFieldsFit(confirmed);
    }

    private static boolean storableTimeBased(ItemConfirmed confirmed) {
        return confirmed.timeBased()
                && confirmed.durationMinutesValid()
                && BoostEffect.isBoost(confirmed.itemEffect())
                && confirmed.multiplierValid()
                && commonFieldsFit(confirmed);
    }

    private static boolean commonFieldsFit(ItemConfirmed confirmed) {
        return fits(confirmed.orderId(), IDENTIFIER_MAX_LENGTH)
                && knownScope(confirmed.applicableChallengeScope())
                && confirmed.usableInExamsValid()
                && fits(confirmed.catalogItemId(), IDENTIFIER_MAX_LENGTH)
                && fits(confirmed.itemName(), NAME_MAX_LENGTH)
                && fits(confirmed.itemType(), ATTRIBUTE_MAX_LENGTH)
                && fits(confirmed.itemEffect(), ATTRIBUTE_MAX_LENGTH);
    }

    private static boolean knownScope(String scope) {
        return scope != null && Arrays.stream(ApplicableChallengeScope.values())
                .anyMatch(known -> known.name().equals(scope));
    }

    private static boolean fits(String value, int maxLength) {
        return !isBlank(value) && value.length() <= maxLength;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
