package ar.edu.utn.frc.tup.p4.dtos.accounts.economy;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesLedgerEntryView;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.UUID;

/**
 * One movement of a cohort, for its teaching staff. The entry is the same one the history of the
 * student returns, so a client reads it with the same mapping: exactly one of coins, lives and item
 * is present, the one named by resource.
 * @param resource ledger of the movement
 * @param studentId student the account belongs to
 * @param coins the coins entry, only when resource is COINS
 * @param lives the lives entry, only when resource is LIVES
 * @param item the item movement, only when resource is ITEMS
 * @param requestedByRole role of who asked for a reversal or a manual grant; null in every other entry
 * @param requestedBy person who decided a manual grant; null in every other entry
 * @param transactionRef transaction of the entry within its student (#456): its phase, its order
 *                       or attempt and, for a rectification, its revision; null for an entry that
 *                       joins nothing
 */
@SuppressWarnings("PMD.CommentSize") // one @param per component
public record CourseMovementEntry(
        MovementResource resource,
        @JsonProperty("student_id") String studentId,
        LedgerEntryView coins,
        LivesLedgerEntryView lives,
        ItemMovementEntryResponse item,
        @JsonProperty("requested_by_role") ActorRole requestedByRole,
        @JsonProperty("requested_by") UUID requestedBy,
        @JsonProperty("transaction_ref") String transactionRef) {
}
