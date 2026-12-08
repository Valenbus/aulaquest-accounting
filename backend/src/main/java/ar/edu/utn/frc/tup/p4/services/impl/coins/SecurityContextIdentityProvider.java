package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.configs.GatewayActor;
import ar.edu.utn.frc.tup.p4.configs.GatewayActors;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import java.util.HashSet;
import java.util.Set;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.stereotype.Service;

/**
 * Resolves the current actor from the Spring Security Authentication that the
 * gateway filter established from private-network headers. No header is read
 * directly here: the reading is GatewayActors (PAT-04), this is the view of
 * coins, where the scopes of a service count as roles.
 */
@Service
public class SecurityContextIdentityProvider implements CoinsIdentityProvider {

    /**
     * Stateless provider; no fields to initialize. Declared explicitly only
     * because AtLeastOneConstructor requires it; UnnecessaryConstructor and
     * UncommentedEmptyConstructor otherwise object to the resulting empty
     * body, an unavoidable conflict between those three rules for a
     * stateless class.
     */
    @SuppressWarnings({"PMD.UnnecessaryConstructor", "PMD.UncommentedEmptyConstructor"})
    public SecurityContextIdentityProvider() {
    }

    /** {@inheritDoc} */
    @Override
    public ActorIdentity currentActor() {
        // No identity is a 401, like the accounts provider (tpi-accounting#247).
        GatewayActor actor = GatewayActors.current().orElseThrow(() ->
                new AuthenticationCredentialsNotFoundException("No verified gateway identity in the request context"));
        Set<String> roles = new HashSet<>(actor.roles());
        roles.addAll(actor.scopes());
        return new ActorIdentity(actor.subject(), roles);
    }
}
