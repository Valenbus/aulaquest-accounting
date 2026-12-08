package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AuthenticatedActor;

/** Provides the principal established from headers verified by the private Gateway. */
public interface AccountIdentityProvider {

    /**
     * Resolves verified identity without database writes or account locks.
     * An X-User-Id alone is insufficient. The Gateway principal type and roles must be present.
     * @return authenticated actor, never null
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if identity is unverified
     */
    AuthenticatedActor currentActor();
}
