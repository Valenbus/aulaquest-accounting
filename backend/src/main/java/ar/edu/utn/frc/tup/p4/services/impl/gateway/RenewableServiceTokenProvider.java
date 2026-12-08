package ar.edu.utn.frc.tup.p4.services.impl.gateway;

import ar.edu.utn.frc.tup.p4.authz.ServiceTokenProvider;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

// The starter caches each token until it expires and cannot drop one. So
// every organization gets its own provider, and a rejected token replaces
// only the provider of that organization: the others keep their cache.
/** The shared provider of the authz-starter, renewable per organization. */
public final class RenewableServiceTokenProvider implements ServiceTokenProvider {

    /** Builds a provider with an empty cache. */
    private final Supplier<ServiceTokenProvider> factory;

    /** Provider of each organization; empty key for calls without one. */
    private final Map<Optional<UUID>, ServiceTokenProvider> providers = new ConcurrentHashMap<>();

    /**
     * Builds the providers on demand.
     * @param freshProvider builds a provider with an empty cache
     */
    public RenewableServiceTokenProvider(Supplier<ServiceTokenProvider> freshProvider) {
        this.factory = freshProvider;
    }

    /**
     * {@inheritDoc}
     */
    @Override
    public String token(String audience, Collection<String> scopes, UUID onBehalfOf, UUID organizationId) {
        return providerOf(organizationId).token(audience, scopes, onBehalfOf, organizationId);
    }

    // Compare and set: renews only if the current provider still hands out
    // the rejected token. When two calls get a 401 at once, the second one
    // finds the provider the first one built and leaves it alone.
    /**
     * Drops the cached tokens of one organization after the Gateway rejects one.
     * @param audience audience of the rejected token
     * @param scopes scopes of the rejected token
     * @param organizationId organization of the rejected token
     * @param rejectedToken the token the Gateway rejected
     */
    public void renew(String audience, Collection<String> scopes, UUID organizationId, String rejectedToken) {
        Optional<UUID> key = Optional.ofNullable(organizationId);
        ServiceTokenProvider used = providerOf(organizationId);
        if (stillHandsOut(used, audience, scopes, organizationId, rejectedToken)) {
            providers.replace(key, used, factory.get());
        }
    }

    // A provider that cannot even answer is replaced as well.
    @SuppressWarnings("PMD.AvoidCatchingGenericException") // any failure means renew
    private static boolean stillHandsOut(ServiceTokenProvider used, String audience, Collection<String> scopes,
                                         UUID organizationId, String rejectedToken) {
        try {
            return rejectedToken.equals(used.token(audience, scopes, null, organizationId));
        } catch (RuntimeException failure) {
            return true;
        }
    }

    private ServiceTokenProvider providerOf(UUID organizationId) {
        return providers.computeIfAbsent(Optional.ofNullable(organizationId), ignored -> factory.get());
    }
}
