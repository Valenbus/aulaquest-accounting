package ar.edu.utn.frc.tup.p4.services.coins.ports;

import java.math.BigDecimal;
import java.util.UUID;

/**
 * The stored balance of one account, read without a lock for a batch
 * reconciliation. It is a snapshot: the reconciliation confirms with a lock
 * every account that does not match before it alerts.
 * @param accountId internal account identifier
 * @param studentId external student of the account
 * @param courseCohortId external cohort of the account
 * @param totalBalance stored total balance
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CoinsBalanceSnapshot(UUID accountId, String studentId, String courseCohortId,
                                   BigDecimal totalBalance) {
}
