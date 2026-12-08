package ar.edu.utn.frc.tup.p4.exceptions.coins;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinLedgerReversalRejectionReason;

/**
 * A reversal request that ended as a declared business rejection. The handler
 * throws it out of the attempt transaction so the whole attempt rolls back, and
 * catches it right after to answer in a second, independent transaction.
 * It carries where the reply goes (aggregate id and partition key), already
 * resolved by the attempt, so answering reads nothing again.
 * It never leaves the handler.
 */
public final class CoinReversalRejectedException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /** Typed reason published in COIN_LEDGER_REVERSAL_REJECTED. */
    private final transient CoinLedgerReversalRejectionReason reason;
    /** Aggregate id of the reply: the account, or the entry if it is missing. */
    private final String replyAggregateId;
    /** Partition key of the reply: studentId:courseId, or the entry if missing. */
    private final String replyPartitionKey;

    /**
     * Creates a rejection.
     * @param rejectionReason typed reason to publish
     * @param message detail of the business exception, never published
     * @param cause the business exception that caused it
     * @param aggregateId aggregate id of the reply
     * @param partitionKey partition key of the reply
     */
    public CoinReversalRejectedException(CoinLedgerReversalRejectionReason rejectionReason, String message,
                                         Throwable cause, String aggregateId, String partitionKey) {
        super(message, cause);
        this.reason = rejectionReason;
        this.replyAggregateId = aggregateId;
        this.replyPartitionKey = partitionKey;
    }

    /**
     * Typed reason of the rejection.
     * @return the reason to publish
     */
    public CoinLedgerReversalRejectionReason getReason() {
        return reason;
    }

    /**
     * Aggregate id of the reply.
     * @return the account id, or the ledger entry id when the entry does not exist
     */
    public String getReplyAggregateId() {
        return replyAggregateId;
    }

    /**
     * Partition key of the reply.
     * @return studentId:courseId, or the ledger entry id when the entry does not exist
     */
    public String getReplyPartitionKey() {
        return replyPartitionKey;
    }
}
