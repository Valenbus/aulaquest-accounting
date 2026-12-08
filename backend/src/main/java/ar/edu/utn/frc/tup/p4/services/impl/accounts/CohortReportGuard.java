package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.services.accounts.AccountAuthorizationService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountIdentityProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Refuses a cohort-wide report when the cohort is not in the organization of the caller. Only
 * present with the Courses lookups (app.accounts.queries-enabled), like every other check that
 * asks Courses; the report controllers skip it when it is absent.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "queries-enabled", havingValue = "true")
public class CohortReportGuard {
    private final AccountAuthorizationService authorization;
    private final AccountIdentityProvider identity;

    /**
     * Checks that the cohort belongs to the caller organization.
     * @param courseCohortId cohort of the requested report
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountAccessDeniedException if it does not
     */
    public void requireInOrganization(String courseCohortId) {
        authorization.authorizeCohortInOrganization(identity.currentActor(), courseCohortId);
    }
}
