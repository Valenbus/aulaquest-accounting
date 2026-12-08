package ar.edu.utn.frc.tup.p4.dtos.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldPurchaseReference;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * A Market hold command whose format was already validated by the listener.
 * Business rules (balance, hold state, amounts) are still pending: the service checks them.
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
public sealed interface HoldCommand {

    /** @return command type this record answers to */
    CoinHoldCommandType type();

    /**
     * Validated HOLD_CREATE_REQUESTED.
     * @param studentId external student identifier
     * @param courseId external course identifier
     * @param orderId Market order, already checked to have UUID format
     * @param orderType kind of order
     * @param amount coins to hold, not yet checked to be positive
     * @param ttlSeconds hold lifetime as received, null when omitted
     * @param reference offer and quantity sold, opaque; NONE when Market sent neither
     */
    record Create(String studentId, String courseId, String orderId, HoldOrderType orderType,
                  BigDecimal amount, Long ttlSeconds, HoldPurchaseReference reference) implements HoldCommand {
        /** {@inheritDoc} */
        @Override
        public CoinHoldCommandType type() {
            return CoinHoldCommandType.HOLD_CREATE_REQUESTED;
        }
    }

    /**
     * Validated HOLD_INCREASE_REQUESTED.
     * @param holdId hold to increase
     * @param newTotalAmount new total of the bid
     */
    record Increase(UUID holdId, BigDecimal newTotalAmount) implements HoldCommand {
        /** {@inheritDoc} */
        @Override
        public CoinHoldCommandType type() {
            return CoinHoldCommandType.HOLD_INCREASE_REQUESTED;
        }
    }

    /**
     * Validated HOLD_CONFIRM_REQUESTED.
     * @param holdId hold to confirm
     * @param settlement how the auction ended for this bid; null when Market did not say
     */
    record Confirm(UUID holdId, AuctionSettlement settlement) implements HoldCommand {
        /**
         * Confirm without a settlement, as Market sends it for a purchase or a won auction.
         * @param hold hold to confirm
         */
        public Confirm(UUID hold) {
            this(hold, null);
        }

        /** {@inheritDoc} */
        @Override
        public CoinHoldCommandType type() {
            return CoinHoldCommandType.HOLD_CONFIRM_REQUESTED;
        }
    }

    /**
     * Validated HOLD_RELEASE_REQUESTED.
     * @param holdId hold to release
     * @param releaseReason one of the reasons Market may send
     */
    record Release(UUID holdId, HoldReleaseReason releaseReason) implements HoldCommand {
        /** {@inheritDoc} */
        @Override
        public CoinHoldCommandType type() {
            return CoinHoldCommandType.HOLD_RELEASE_REQUESTED;
        }
    }
}
