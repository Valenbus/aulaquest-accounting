package ar.edu.utn.frc.tup.p4.services.accounts;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import jakarta.annotation.PostConstruct;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Counts the reads of the per-cohort PAR-12 cache without high-cardinality metric labels. */
@Component
@RequiredArgsConstructor
public class Par12Metrics {
    private static final Logger LOGGER = LoggerFactory.getLogger(Par12Metrics.class);

    /** Cache reads and committed refreshes. */
    public static final String CACHE_METRIC = "accounting.par12.cache";
    /**
     * Bounded results for the cache counter. FRESH_REUSE: a new account took a value read for
     * its cohort within the fresh window, or waited for the GET already in flight (#510).
     */
    public enum CacheResult { HIT, MISS, REFRESH, FRESH_REUSE }

    /** Each GET of PAR-12 to Courses, by why it was asked and how it ended (#509, LIFE-02). */
    public static final String FETCH_METRIC = "accounting.par12.fetch";

    /** Why PAR-12 was asked to Courses: the action tag. */
    public enum FetchAction {
        /** forCohort or prefetch found no fresh value in the cache. */
        CACHE_MISS,
        /** freshForCohort, the new account: never from the cache. */
        FRESH
    }

    /** How a GET of PAR-12 ended: the result tag. */
    public enum FetchResult {
        /** Courses answered a valid PAR-12. */
        FETCHED,
        /** Courses could not be reached or refused the call (GatewayCallException). */
        UNAVAILABLE,
        /** Courses answered something that is not a valid PAR-12 of that cohort. */
        INVALID
    }

    private final MeterRegistry registry;

    /** Creates zero-valued series so the first read is visible to increase(). */
    @PostConstruct
    public void initializeCounters() {
        for (CacheResult result : CacheResult.values()) {
            cacheCounter(result);
        }
        for (FetchAction action : FetchAction.values()) {
            for (FetchResult result : FetchResult.values()) {
                fetchCounter(action, result);
            }
        }
    }

    /**
     * Counts one GET of PAR-12 to Courses. A failure has no other trace than its WARN: without
     * this an outage of PAR-12 only shows up when the DLT grows.
     * @param action why it was asked
     * @param result how it ended
     */
    public void fetch(FetchAction action, FetchResult result) {
        // A metric never changes the result of the read.
        try {
            fetchCounter(action, result).increment();
        } catch (RuntimeException failure) {
            LOGGER.warn("Could not count {}", FETCH_METRIC, failure);
        }
    }

    private Counter fetchCounter(FetchAction action, FetchResult result) {
        return Counter.builder(FETCH_METRIC)
                .description("GETs of PAR-12 to Courses by why they were asked and how they ended")
                .tag("action", action.name().toLowerCase(Locale.ROOT))
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }

    /** Counts one cache read or a refresh after a successful commit. */
    public void cache(CacheResult result) {
        cacheCounter(result).increment();
    }

    private Counter cacheCounter(CacheResult result) {
        return Counter.builder(CACHE_METRIC)
                .description("PAR-12 cache reads and committed refreshes")
                .tag("result", result.name().toLowerCase(Locale.ROOT))
                .register(registry);
    }
}
