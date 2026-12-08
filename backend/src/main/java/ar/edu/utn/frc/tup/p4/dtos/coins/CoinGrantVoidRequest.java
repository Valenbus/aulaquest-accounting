package ar.edu.utn.frc.tup.p4.dtos.coins;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

/**
 * Void of one manual grant entry.
 * @param voidId identifier the front generates: a retry with the same one answers the first result
 * @param reason optional text of the admin, up to the length of the ledger description
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
public record CoinGrantVoidRequest(
        @NotNull @JsonProperty("void_id") UUID voidId,
        @Size(max = CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH) String reason) {
}
