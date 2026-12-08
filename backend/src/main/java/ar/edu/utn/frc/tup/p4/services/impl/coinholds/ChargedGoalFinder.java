package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CollectiveChargeCommand;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.coinholds.CollectiveChargeService;
import java.math.BigDecimal;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Recognizes a collective goal charged before and asked again with another event_id (Market's
 * option B, issue 311, HU134): the batch lists exactly the COMMITTED contributions of the goal,
 * for the same total and the same settlement as the first charge.
 *
 * <p>Read without locks: COMMITTED is terminal and a debit entry never changes. The settlement
 * is read from the ledger, because the hold does not keep it.</p>
 */
@SuppressWarnings("PMD.CommentSize") // documents when a batch counts as a resend of the first charge
final class ChargedGoalFinder {

    /** Read without a lock: the COMMITTED contributions of the goal. */
    private final CoinHoldRepository holds;

    /** How each contribution was charged, from the type of its debit entry. */
    private final CollectiveChargeService collectiveCharge;

    /**
     * Wires the reads.
     * @param holdRepository reads the COMMITTED contributions of a goal
     * @param collectiveChargeService reads how each contribution was charged
     */
    ChargedGoalFinder(CoinHoldRepository holdRepository, CollectiveChargeService collectiveChargeService) {
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.collectiveCharge = Objects.requireNonNull(collectiveChargeService, "collectiveCharge");
    }

    /**
     * Finds the first charge of the goal the command asks for, if the command is that same batch.
     * @param command batch Market sent
     * @param chargeOrder order in which a batch charges its contributions
     * @return the contributions of the first charge, in charge order, and their total; empty when
     *     the goal was not charged or the command differs from its first charge
     */
    Optional<ChargedGoal> find(CollectiveChargeCommand command, Comparator<CoinHoldEntity> chargeOrder) {
        List<CoinHoldEntity> committed = holds.findCommittedByCourseOrder(command.courseCohortId(),
                command.orderId());
        Set<UUID> committedIds = new HashSet<>();
        BigDecimal total = BigDecimal.ZERO;
        for (CoinHoldEntity hold : committed) {
            if (hold.getOrderType() != HoldOrderType.COLLECTIVE_PURCHASE) {
                return Optional.empty();
            }
            committedIds.add(hold.getId());
            total = total.add(hold.getAmount());
        }
        if (committedIds.isEmpty() || !committedIds.equals(new HashSet<>(command.expectedHoldIds()))
                || total.compareTo(command.expectedTotalAmount()) != 0
                || !chargedWith(committed, command)) {
            return Optional.empty();
        }
        return Optional.of(new ChargedGoal(committed.stream().sorted(chargeOrder).map(CoinHoldEntity::getId)
                .toList(), total));
    }

    private boolean chargedWith(List<CoinHoldEntity> committed, CollectiveChargeCommand command) {
        return committed.stream().allMatch(hold -> collectiveCharge
                .chargedSettlementOf(hold.getAccountId(), command.orderId())
                .filter(command.settlement()::equals)
                .isPresent());
    }

    /**
     * A goal charged before.
     * @param holdIds its contributions, in the order the batch charged them
     * @param total what the batch debited
     */
    record ChargedGoal(List<UUID> holdIds, BigDecimal total) {
    }
}
