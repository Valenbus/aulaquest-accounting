package ar.edu.utn.frc.tup.p4.repositories;

import jakarta.persistence.Query;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

/** SCALE-04 (#528): the time cap reaches the query in whole seconds, never as "no cap". */
class AnalyticQueriesTest {

    @Test
    void theCapGoesOnTheQueryAsTheStandardHint() {
        Query query = mock(Query.class);

        Query bounded = new AnalyticQueries(Duration.ofSeconds(5)).bounded(query);

        assertSame(query, bounded);
        verify(query).setHint("jakarta.persistence.query.timeout", 5000);
    }

    @Test
    void aCapIsRoundedUpToWholeSecondsBecauseJdbcOnlyTakesSeconds() {
        assertEquals(2000, new AnalyticQueries(Duration.ofMillis(1500)).capMillis());
        // Below a second it would become 0, which JDBC reads as "no cap".
        assertEquals(1000, new AnalyticQueries(Duration.ofMillis(1)).capMillis());
        assertEquals(1000, new AnalyticQueries(Duration.ofNanos(1)).capMillis());
    }

    @Test
    void noCapOrAnEndlessOneDoesNotStart() {
        assertThrows(IllegalArgumentException.class, () -> new AnalyticQueries(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new AnalyticQueries(Duration.ofSeconds(-1)));
        assertThrows(IllegalArgumentException.class, () -> new AnalyticQueries(Duration.ofHours(2)));
    }
}
