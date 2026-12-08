package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * One GET of PAR-12 per cohort in flight for new accounts (#510,
 * SCALE-01). The other new accounts of that cohort wait for its answer,
 * or its failure, at most the limit of the call itself (review of #595).
 */
final class CohortFetchInFlight {

    /** Logger of a waiter that gave up. */
    private static final Logger LOGGER = LoggerFactory.getLogger(CohortFetchInFlight.class);

    /** The GET in flight per cohort; an entry lives only while its GET runs. */
    private final ConcurrentMap<String, CompletableFuture<LifeParameters>> inFlight = new ConcurrentHashMap<>();

    /** Most a waiter waits for the GET in flight. */
    private final Duration maxWait;

    /**
     * Creates the registry of calls in flight.
     * @param waitForInFlight most a waiter waits; must be positive
     */
    CohortFetchInFlight(Duration waitForInFlight) {
        if (waitForInFlight == null || waitForInFlight.isNegative() || waitForInFlight.isZero()) {
            throw new IllegalArgumentException("app.lives.course-parameters.fresh-wait must be positive");
        }
        this.maxWait = waitForInFlight;
    }

    /**
     * Makes the GET of the cohort, or waits for the one already in flight.
     * @param key cohort, as the cache keys it
     * @param fetch the GET to Courses
     * @param onShared runs when this caller got the answer of another one
     * @return the answer of Courses
     */
    LifeParameters fetchOnce(String key, Supplier<LifeParameters> fetch, Runnable onShared) {
        CompletableFuture<LifeParameters> mine = new CompletableFuture<>();
        CompletableFuture<LifeParameters> running = inFlight.putIfAbsent(key, mine);
        if (running != null) {
            LifeParameters shared = awaitAnswer(running);
            onShared.run();
            return shared;
        }
        try {
            LifeParameters parameters = fetch.get();
            mine.complete(parameters);
            return parameters;
        } catch (RuntimeException failure) {
            mine.completeExceptionally(failure);
            throw failure;
        } finally {
            // An Error or anything else that skipped both paths must not leave the waiters hanging.
            if (!mine.isDone()) {
                mine.completeExceptionally(new LifeParametersUnavailableException());
            }
            inFlight.remove(key, mine);
        }
    }

    // The waiter throws the original failure of the GET in flight, with its own stack trace:
    // the ExecutionException is only the envelope of the future. It never waits longer than the
    // call itself could last: if the thread of the GET hangs, the waiter fails and its event is
    // retried, instead of holding the listener up to max.poll.interval.ms.
    @SuppressWarnings("PMD.PreserveStackTrace")
    private LifeParameters awaitAnswer(CompletableFuture<LifeParameters> running) {
        try {
            return running.get(maxWait.toMillis(), TimeUnit.MILLISECONDS);
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof RuntimeException cause) {
                throw cause;
            }
            throw new LifeParametersUnavailableException(failure.getCause());
        } catch (TimeoutException tooLong) {
            LOGGER.warn("PAR-12 GET in flight for the same cohort did not end within {}", maxWait);
            throw new LifeParametersUnavailableException();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new LifeParametersUnavailableException();
        }
    }
}
