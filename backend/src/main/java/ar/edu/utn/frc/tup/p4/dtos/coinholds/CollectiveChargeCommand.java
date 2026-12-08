package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * One COLLECTIVE_PURCHASE_CONFIRM_REQUESTED already read and checked in format.
 *
 * <p>The charge is all or nothing: {@code expectedHoldIds} and {@code expectedTotalAmount}
 * are what Market believes it is charging, and the batch is rejected when the stored holds
 * do not match them. Nothing is guessed from the database: a hold that Market did not list
 * is never charged.</p>
 *
 * @param orderId goal reference shared by every contribution, the goal_ref of Market
 * @param courseCohortId cohort of the goal, carried for the partition key of the reply
 * @param expectedHoldIds holds Market expects to charge, without repeats and never empty
 * @param expectedTotalAmount sum Market expects to charge, positive
 * @param settlement whether the goal was reached or forfeited
 */
@SuppressWarnings("PMD.CommentSize") // documents the all-or-nothing contract
public record CollectiveChargeCommand(String orderId, String courseCohortId, List<UUID> expectedHoldIds,
                                      BigDecimal expectedTotalAmount, CollectiveSettlement settlement) {

    /**
     * Keeps the list immutable so the batch cannot be reordered after validation.
     * @param orderId goal reference shared by every contribution
     * @param courseCohortId cohort of the goal
     * @param expectedHoldIds holds Market expects to charge
     * @param expectedTotalAmount sum Market expects to charge
     * @param settlement whether the goal was reached or forfeited
     */
    public CollectiveChargeCommand {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(courseCohortId, "courseCohortId");
        Objects.requireNonNull(expectedTotalAmount, "expectedTotalAmount");
        Objects.requireNonNull(settlement, "settlement");
        expectedHoldIds = List.copyOf(Objects.requireNonNull(expectedHoldIds, "expectedHoldIds"));
    }

    /**
     * Number of holds the batch has to charge, used for the size limit and the reply.
     * @return how many holds Market listed
     */
    public int size() {
        return expectedHoldIds.size();
    }
}
