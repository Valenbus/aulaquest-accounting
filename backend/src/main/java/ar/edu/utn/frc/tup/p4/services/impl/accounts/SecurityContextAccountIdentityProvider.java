package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.configs.GatewayActor;
import ar.edu.utn.frc.tup.p4.configs.GatewayActors;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import lombok.NoArgsConstructor;
import org.springframework.stereotype.Component;

/**
 * Adapts the authenticated Gateway principal to account authorization. Always
 * loaded: it only reads the SecurityContext and exposes no route, so the ADMIN
 * audit lines of lives can resolve their actor even with the account queries
 * off (app.accounts.queries-enabled). The reading is GatewayActors (PAT-04).
 */
@Component
@NoArgsConstructor
public class SecurityContextAccountIdentityProvider implements AccountIdentityProvider {

    @Override
    public AuthenticatedActor currentActor() {
        GatewayActor actor = GatewayActors.current().orElseThrow(
                () -> new AccountAccessDeniedException(AccountAccessDeniedException.Reason.UNAUTHENTICATED));
        return new AuthenticatedActor(actor.subject(), actor.roles());
    }
}
