package ar.edu.utn.frc.tup.p4.gateway;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import ar.edu.utn.frc.tup.p4.authz.ServiceTokenUnavailableException;
import ar.edu.utn.frc.tup.p4.services.impl.gateway.RenewableServiceTokenProvider;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

/**
 * The renewable wrapper of the starter's provider: a provider per organization,
 * and a renewal that only touches the organization whose token was rejected.
 */
class RenewableServiceTokenProviderTest {

    private static final String AUDIENCE = "course-service";
    private static final List<String> SCOPES = List.of("course.enrollment.read");
    private static final UUID ORGANIZATION = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final UUID OTHER = UUID.fromString("22222222-2222-4222-8222-222222222222");

    private final AtomicInteger built = new AtomicInteger();

    /** Each provider built hands out its own token, per organization. */
    private final RenewableServiceTokenProvider tokens = new RenewableServiceTokenProvider(() -> {
        int generation = built.getAndIncrement();
        return (audience, scopes, onBehalfOf, organizationId) -> organizationId + "-" + generation;
    });

    private String tokenOf(UUID organizationId) {
        return tokens.token(AUDIENCE, SCOPES, null, organizationId);
    }

    @Test
    @DisplayName("Cada organización tiene su propio proveedor")
    void eachOrganizationHasItsOwnProvider() {
        assertEquals(ORGANIZATION + "-0", tokenOf(ORGANIZATION));
        assertEquals(OTHER + "-1", tokenOf(OTHER));
        assertEquals(ORGANIZATION + "-0", tokenOf(ORGANIZATION), "cached, not built again");
        assertEquals(2, built.get());
    }

    @Test
    @DisplayName("Renovar una organización no vacía el caché de las demás")
    void renewingOneOrganizationKeepsTheOthers() {
        String rejected = tokenOf(ORGANIZATION);
        String other = tokenOf(OTHER);

        tokens.renew(AUDIENCE, SCOPES, ORGANIZATION, rejected);

        assertNotEquals(rejected, tokenOf(ORGANIZATION));
        assertEquals(other, tokenOf(OTHER));
    }

    @Test
    @DisplayName("Dos 401 del mismo token renuevan una sola vez: el segundo no pisa al primero")
    void twoRejectionsOfTheSameTokenRenewOnce() {
        String rejected = tokenOf(ORGANIZATION);

        tokens.renew(AUDIENCE, SCOPES, ORGANIZATION, rejected);
        String renewed = tokenOf(ORGANIZATION);
        tokens.renew(AUDIENCE, SCOPES, ORGANIZATION, rejected);

        assertEquals(renewed, tokenOf(ORGANIZATION));
        assertEquals(2, built.get());
    }

    @Test
    @DisplayName("Un proveedor que ni siquiera responde también se reemplaza")
    void aProviderThatFailsIsReplaced() {
        AtomicInteger providers = new AtomicInteger();
        RenewableServiceTokenProvider failing = new RenewableServiceTokenProvider(() -> {
            int generation = providers.getAndIncrement();
            ServiceTokenProvider provider = (audience, scopes, onBehalfOf, organizationId) -> {
                if (generation == 0) {
                    throw new ServiceTokenUnavailableException();
                }
                return "token-" + generation;
            };
            return provider;
        });

        failing.renew(AUDIENCE, SCOPES, ORGANIZATION, "old");

        assertEquals("token-1", failing.token(AUDIENCE, SCOPES, null, ORGANIZATION));
    }
}
