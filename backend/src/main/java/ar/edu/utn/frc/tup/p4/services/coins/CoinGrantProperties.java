package ar.edu.utn.frc.tup.p4.services.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Positive;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.util.Set;

/**
 * What the PO has not closed about coins moved by hand, as configuration: an answer is a value
 * here, never a code change or a migration. Bound only while app.coins.grant.enabled is true; an
 * invalid value stops the application at startup. The limit of the amount is not here: an
 * administrator sets it in Backoffice ({@link CoinGrantLimits}).
 * @param allowedRoles who may do it: PROFESSOR, ADMIN or both
 * @param allowedTargets how recipients may be chosen
 * @param debitEnabled whether coins may also be taken away
 * @param maxStudents limit of students per operation, null without a limit
 */
@SuppressWarnings("PMD.CommentSize") // the rule is explained where it applies
@Validated
@ConfigurationProperties(prefix = "app.coins.grant")
public record CoinGrantProperties(@NotEmpty Set<ActorRole> allowedRoles,
                                  @NotEmpty Set<CoinGrantTarget> allowedTargets,
                                  boolean debitEnabled,
                                  @Positive Integer maxStudents) {
}
