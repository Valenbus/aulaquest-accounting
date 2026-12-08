package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidLifeParameterResponseException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.LifeParametersUnavailableException;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.Par12Metrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * Effective PAR-12 per cohort, read from Courses (decision 2026-10-20): Courses is the only one
 * that knows whether a cohort overrides the global value of Backoffice.
 * There is no event for a cohort override, so the value is asked on demand and kept a short time
 * per cohort (app.lives.course-parameters.cache-ttl; zero turns the cache off). Under an account
 * lock the value is never asked: it is prefetched before the transaction (prefetch / prefetched),
 * which works with the cache off too. Without an answer
 * of Courses nothing is credited and no account is created: an expired entry is never used as a
 * fallback and the PRD default is never applied.
 * A new account takes a value read for its cohort within app.lives.course-parameters.fresh-window
 * (decision 2026-11-19, #510): a mass enrollment asks Courses once per cohort and window, with a
 * single call in flight per cohort, instead of once per student. Zero asks every time. The others
 * wait for that call at most app.lives.course-parameters.fresh-wait, the limit of the call itself.
 */
@Service
public class CourseLifeParametersService implements LifeParametersProvider {
    private static final Logger LOGGER = LoggerFactory.getLogger(CourseLifeParametersService.class);
    private static final Prefetch NOTHING_PREFETCHED = () -> { };
    /**
     * Default wait for the GET in flight: the limit of that call (token and call, 2 s to connect
     * and 5 s to read each, once more if the token is renewed), so it never waits longer.
     */
    private static final Duration DEFAULT_IN_FLIGHT_WAIT = Duration.ofSeconds(30);

    private final CourseLifeParametersClient client;
    private final Par12Metrics metrics;
    private final Duration ttl;
    private final Duration freshWindow;
    private final Clock clock;
    // One entry per cohort: bounded by the cohorts of the platform, each a few bytes.
    private final ConcurrentMap<String, Cached> cache = new ConcurrentHashMap<>();
    /** Last answer of Courses per cohort and when it arrived, for the fresh window; bounded like cache. */
    private final ConcurrentMap<String, Fetched> lastFetched = new ConcurrentHashMap<>();
    /** The GET of a new account in flight per cohort: the others wait for it. */
    private final CohortFetchInFlight freshInFlight;
    /** What each thread prefetched, until the operation closes its handle (never shared). */
    private final ThreadLocal<Map<String, LifeParameters>> prefetchedByThread =
            ThreadLocal.withInitial(HashMap::new);
    /** Why a prefetch failed, so prefetched can give it as the cause (same lifetime). */
    private final ThreadLocal<Map<String, LifeParametersUnavailableException>> failedByThread =
            ThreadLocal.withInitial(HashMap::new);

    /**
     * Builds the provider with the system clock and no fresh window.
     * @param parametersClient reader of Courses
     * @param parameterMetrics cache counter
     * @param cacheTtl how long a value of Courses is reused; zero or negative disables the cache
     */
    public CourseLifeParametersService(CourseLifeParametersClient parametersClient, Par12Metrics parameterMetrics,
                                       Duration cacheTtl) {
        this(parametersClient, parameterMetrics, cacheTtl, Duration.ZERO, Clock.systemUTC());
    }

    /**
     * Builds the provider of the application, with the system clock.
     * @param parametersClient reader of Courses
     * @param parameterMetrics cache counter
     * @param cacheTtl how long a value of Courses is reused; zero or negative disables the cache
     * @param newAccountWindow how old a value a new account accepts; zero always asks Courses
     * @param waitForInFlight most a new account waits for the GET in flight of its cohort
     */
    @Autowired
    public CourseLifeParametersService(CourseLifeParametersClient parametersClient, Par12Metrics parameterMetrics,
                                       @Value("${app.lives.course-parameters.cache-ttl:PT60S}") Duration cacheTtl,
                                       @Value("${app.lives.course-parameters.fresh-window:PT10S}")
                                       Duration newAccountWindow,
                                       @Value("${app.lives.course-parameters.fresh-wait:PT30S}")
                                       Duration waitForInFlight) {
        this(parametersClient, parameterMetrics, cacheTtl, newAccountWindow, waitForInFlight, Clock.systemUTC());
    }

    CourseLifeParametersService(CourseLifeParametersClient parametersClient, Par12Metrics parameterMetrics,
                                Duration cacheTtl, Clock timeSource) {
        this(parametersClient, parameterMetrics, cacheTtl, Duration.ZERO, timeSource);
    }

    CourseLifeParametersService(CourseLifeParametersClient parametersClient, Par12Metrics parameterMetrics,
                                Duration cacheTtl, Duration newAccountWindow, Clock timeSource) {
        this(parametersClient, parameterMetrics, cacheTtl, newAccountWindow, DEFAULT_IN_FLIGHT_WAIT, timeSource);
    }

    CourseLifeParametersService(CourseLifeParametersClient parametersClient, Par12Metrics parameterMetrics,
                                Duration cacheTtl, Duration newAccountWindow, Duration waitForInFlight,
                                Clock timeSource) {
        this.freshInFlight = new CohortFetchInFlight(waitForInFlight);
        this.client = parametersClient;
        this.metrics = parameterMetrics;
        this.ttl = cacheTtl;
        this.freshWindow = newAccountWindow;
        this.clock = timeSource;
    }

    @Override
    public LifeParameters forCohort(String courseCohortId) {
        String key = key(courseCohortId);
        Cached entry = cache.get(key);
        if (entry != null && entry.isFreshAt(clock.instant())) {
            metrics.cache(Par12Metrics.CacheResult.HIT);
            return entry.parameters();
        }
        metrics.cache(Par12Metrics.CacheResult.MISS);
        return fetch(courseCohortId, key, Par12Metrics.FetchAction.CACHE_MISS);
    }

    // Not a cache read: it does not count as a miss, so the hit rate only measures forCohort.
    @Override
    public LifeParameters freshForCohort(String courseCohortId) {
        String key = key(courseCohortId);
        if (freshWindow.isZero() || freshWindow.isNegative()) {
            return fetch(courseCohortId, key, Par12Metrics.FetchAction.FRESH);
        }
        Fetched recent = lastFetched.get(key);
        if (recent != null && recent.isWithin(clock.instant(), freshWindow)) {
            metrics.cache(Par12Metrics.CacheResult.FRESH_REUSE);
            return recent.parameters();
        }
        return fetchOncePerCohort(courseCohortId, key);
    }

    // Only one GET per cohort at a time: the other new accounts of that cohort wait for its answer,
    // or for its failure, which they throw too (the event is retried, as before).
    private LifeParameters fetchOncePerCohort(String courseCohortId, String key) {
        return freshInFlight.fetchOnce(key,
                () -> fetch(courseCohortId, key, Par12Metrics.FetchAction.FRESH),
                () -> metrics.cache(Par12Metrics.CacheResult.FRESH_REUSE));
    }

    @Override
    public Prefetch prefetch(String courseCohortId) {
        if (courseCohortId == null || courseCohortId.isBlank()) {
            return NOTHING_PREFETCHED;
        }
        String key = key(courseCohortId);
        LifeParameters parameters;
        try {
            parameters = forCohort(courseCohortId);
        } catch (LifeParametersUnavailableException exception) {
            // fetch already logged the WARN; prefetched fails inside, where it always failed.
            LOGGER.debug("PAR-12 prefetch failed; the operation will be retried");
            LifeParametersUnavailableException previousFailure = failedByThread.get().put(key, exception);
            return () -> forgetFailure(key, previousFailure);
        }
        Map<String, LifeParameters> ofThisThread = prefetchedByThread.get();
        LifeParameters previous = ofThisThread.put(key, parameters);
        return () -> forget(key, previous);
    }

    @Override
    public LifeParameters prefetched(String courseCohortId) {
        LifeParameters parameters = prefetchedByThread.get().get(key(courseCohortId));
        if (parameters == null) {
            prefetchedByThread.remove();
            // The failure of Courses is the cause: the retry policy tells a down Courses from a refusal.
            throw new LifeParametersUnavailableException(failedByThread.get().get(key(courseCohortId)));
        }
        return parameters;
    }

    private void forgetFailure(String key, LifeParametersUnavailableException previous) {
        Map<String, LifeParametersUnavailableException> ofThisThread = failedByThread.get();
        if (previous == null) {
            ofThisThread.remove(key);
        } else {
            ofThisThread.put(key, previous);
        }
        if (ofThisThread.isEmpty()) {
            failedByThread.remove();
        }
    }

    // A nested prefetch of the same cohort gives the outer one its value back.
    private void forget(String key, LifeParameters previous) {
        Map<String, LifeParameters> ofThisThread = prefetchedByThread.get();
        if (previous == null) {
            ofThisThread.remove(key);
        } else {
            ofThisThread.put(key, previous);
        }
        if (ofThisThread.isEmpty()) {
            prefetchedByThread.remove();
        }
    }

    // Courses gets the id as it came; only the cache entry ignores case.
    private LifeParameters fetch(String courseCohortId, String key, Par12Metrics.FetchAction action) {
        LifeParameters parameters;
        try {
            parameters = client.fetch(courseCohortId);
        } catch (GatewayCallException exception) {
            metrics.fetch(action, Par12Metrics.FetchResult.UNAVAILABLE);
            LOGGER.warn("PAR-12 GET to Courses failed: {}", exception.getMessage());
            throw new LifeParametersUnavailableException(exception);
        } catch (InvalidLifeParameterResponseException exception) {
            metrics.fetch(action, Par12Metrics.FetchResult.INVALID);
            LOGGER.warn("PAR-12 answer of Courses rejected: {}", exception.getMessage());
            throw new LifeParametersUnavailableException(exception);
        }
        metrics.fetch(action, Par12Metrics.FetchResult.FETCHED);
        lastFetched.put(key, new Fetched(parameters, clock.instant()));
        if (!ttl.isZero() && !ttl.isNegative()) {
            cache.put(key, new Cached(parameters, clock.instant().plus(ttl)));
            metrics.cache(Par12Metrics.CacheResult.REFRESH);
        }
        return parameters;
    }

    // Cohort ids are UUIDs: the same cohort written in another case is the same entry.
    private static String key(String courseCohortId) {
        Objects.requireNonNull(courseCohortId, "courseCohortId");
        if (courseCohortId.isBlank()) {
            throw new IllegalArgumentException("Cohort identifier is required");
        }
        return courseCohortId.toLowerCase(Locale.ROOT);
    }

    private record Cached(LifeParameters parameters, Instant expiresAt) {
        boolean isFreshAt(Instant now) {
            return now.isBefore(expiresAt);
        }
    }

    private record Fetched(LifeParameters parameters, Instant fetchedAt) {
        boolean isWithin(Instant now, Duration window) {
            return now.isBefore(fetchedAt.plus(window));
        }
    }
}
