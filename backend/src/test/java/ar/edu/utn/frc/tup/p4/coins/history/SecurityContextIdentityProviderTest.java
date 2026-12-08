package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.services.impl.coins.SecurityContextIdentityProvider;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Without a Gateway identity the coins routes answer 401, like the accounts
 * routes: the global handler maps an AuthenticationException to
 * UNAUTHENTICATED. Before tpi-accounting#247 it was a 403.
 */
class SecurityContextIdentityProviderTest {

    private final SecurityContextIdentityProvider provider = new SecurityContextIdentityProvider();

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("Sin Authentication en el contexto es un problema de autenticacion, no de permisos")
    void noAuthenticationIsUnauthenticated() {
        SecurityContextHolder.clearContext();

        assertThrows(AuthenticationCredentialsNotFoundException.class, provider::currentActor);
    }

    @Test
    @DisplayName("Un pedido anonimo tampoco tiene identidad")
    void anAnonymousRequestIsUnauthenticated() {
        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));

        assertThrows(AuthenticationCredentialsNotFoundException.class, provider::currentActor);
    }
}
