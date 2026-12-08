package ar.edu.utn.frc.tup.p4.services.coinholds;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/**
 * Coin-hold configuration. Bound only while app.holds.commands.enabled is true, and then
 * mandatory: a missing or non-positive value stops the application at startup instead of
 * falling back to a number written in code. These are the factory values: the ones in force
 * are those of the t08.holds.* parameter cache, which starts from them and Backoffice may
 * change.
 * @param directPurchaseTtlSeconds lifetime of a direct purchase hold, decided by Accounting
 * @param auctionMaxTtlSeconds longest lifetime Market may ask for an auction bid, at creation
 *        and when extending (#278)
 * @param collectiveMaxTtlSeconds longest lifetime Market may ask for a collective goal
 *        contribution, at creation and when extending: a goal lasts up to two months (#310)
 */
@SuppressWarnings("PMD.CommentSize") // documents the published contract
@Validated
@ConfigurationProperties(prefix = "app.holds")
public record HoldsProperties(@NotNull @Positive Long directPurchaseTtlSeconds,
                              @NotNull @Positive Long auctionMaxTtlSeconds,
                              @NotNull @Positive Long collectiveMaxTtlSeconds) implements HoldTtlSettings {
}
