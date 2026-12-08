package ar.edu.utn.frc.tup.p4.support;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * PAR-12 comes from Courses per cohort (decision 2026-10-20), and Courses does not run in the
 * integration tests: they mock LifeParametersProvider and answer the same value for every cohort.
 */
public final class CohortLivesStub {
    /** The PRD default the tests relied on before Courses: 3 initial lives, 3 at most. */
    public static final int DEFAULT_LIVES = 3;

    private CohortLivesStub() {
    }

    /**
     * Makes Courses answer these lives for every cohort: cached, fresh or prefetched.
     * @param provider the mocked provider of the test context
     * @param initialLives initial lives of a new account
     * @param maxLives maximum lives of a credit
     */
    public static void answer(LifeParametersProvider provider, int initialLives, int maxLives) {
        LifeParameters parameters = new LifeParameters(1, initialLives, maxLives);
        when(provider.forCohort(anyString())).thenReturn(parameters);
        when(provider.freshForCohort(anyString())).thenReturn(parameters);
        when(provider.prefetched(anyString())).thenReturn(parameters);
    }
}
