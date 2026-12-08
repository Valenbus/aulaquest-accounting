package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;

/**
 * Effective PAR-12 of one cohort, as Courses resolves it (cohort override, or the global value of
 * Backoffice). Accounting never combines both by itself and never invents lives: without an answer
 * of Courses there is no value.
 */
public interface LifeParametersProvider {

    /**
     * Effective PAR-12 of a cohort, possibly served from a short per-cohort cache.
     * For maxLives checks: a change in Courses may take up to the cache TTL to be seen.
     * @param courseCohortId cohort the operation applies to
     * @return version and both life values as one coherent snapshot
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException when
     *         Courses does not answer, refuses the call or answers something unusable
     */
    LifeParameters forCohort(String courseCohortId);

    /**
     * Effective PAR-12 of a cohort for the initial credit of a new account, which is
     * permanent: never from the cache, but it may take a value read for the same cohort
     * within app.lives.course-parameters.fresh-window (10 s, decision 2026-11-19, #510).
     * @param courseCohortId cohort the operation applies to
     * @return version and both life values as one coherent snapshot
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException as forCohort
     */
    LifeParameters freshForCohort(String courseCohortId);

    /**
     * Asks Courses before a transaction opens and keeps the answer for this thread until the
     * returned handle is closed, so the operation reads it under the account lock with
     * {@link #prefetched} and never calls Courses there. Does not throw when Courses fails or
     * answers something unusable: prefetched then fails at the point it always did, so the order
     * of the business rejections does not change.
     * @param courseCohortId cohort the coming operation applies to; null or blank keeps nothing
     * @return handle to close when the operation ends, in a try-with-resources
     */
    Prefetch prefetch(String courseCohortId);

    /**
     * PAR-12 this thread prefetched for the cohort. Never calls Courses: it is the read for a
     * transaction that holds an account lock.
     * @param courseCohortId cohort the operation applies to
     * @return the prefetched snapshot
     * @throws ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException when
     *         nothing was prefetched for it (Courses failed), with that failure as
     *         cause when known: the operation is retried
     */
    LifeParameters prefetched(String courseCohortId);

    /** Handle of a prefetch: closing it forgets the value of this thread. */
    interface Prefetch extends AutoCloseable {
        /** Forgets the prefetched value; never throws. */
        @Override
        void close();
    }
}
