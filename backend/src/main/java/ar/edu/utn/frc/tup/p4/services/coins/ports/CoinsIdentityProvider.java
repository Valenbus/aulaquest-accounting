package ar.edu.utn.frc.tup.p4.services.coins.ports;

import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;

/**
 * Verified identity source for coins history, mirroring Persona 1's
 * {@code AccountIdentityProvider}. Only the platform gateway headers, already
 * consumed into a Spring Security Authentication, produce an identity here.
 */
public interface CoinsIdentityProvider {

    /**
     * Resolves the authenticated actor of the current request.
     * Without a verified identity in the request context it throws Spring
     * Security's AuthenticationCredentialsNotFoundException, answered as 401.
     * @return verified identity, never null
     */
    ActorIdentity currentActor();
}
