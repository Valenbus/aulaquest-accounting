package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import java.math.BigDecimal;
import java.util.UUID;

/**
 * Full specification of one ledger entry to persist, validated inside
 * {@link ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity}.
 * @param ledgerEntryId identifier owned by the writer, immutable forever
 * @param accountId owner account
 * @param amount signed amount; sign must match the movement type
 * @param balanceAfter total balance right after this entry
 * @param movementType movement that fixes sign and emitted event
 * @param sourceReferenceId business reference (challengeId, orderId or grantId)
 * @param reversionOfId original entry for a reversal, null otherwise
 * @param performedByActorId person who decided it, reversal and manual grant only
 * @param performedByActorRole role of that person, reversal and manual grant only
 * @param description optional note, mandatory reason for reversals and manual grants
 * @param createdUser audit actor or technical process
 * @param resultRevision revision of the rectification an adjustment belongs to, null otherwise
 */
@SuppressWarnings("PMD.CommentSize") // required @param tags exceed 6 lines
public record LedgerEntryDraft(UUID ledgerEntryId, UUID accountId, BigDecimal amount, BigDecimal balanceAfter,
                               CoinMovementType movementType, String sourceReferenceId, UUID reversionOfId,
                               UUID performedByActorId, ActorRole performedByActorRole, String description,
                               String createdUser, Integer resultRevision) {
}
