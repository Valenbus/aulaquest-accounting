package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesFilter;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantEntriesQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinGrantEntriesRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.QueryTimeoutException;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * SCALE-04 (#528): a query of an analytic read that cannot finish is cut at its cap
 * (app.analytics.query-timeout, 5 s by default) and reaches the caller as the exception that
 * AnalyticReadExceptionHandler answers with a 503, instead of holding its connection.
 *
 * <p>Runs against real MySQL 8: the cut is Connector/J's KILL QUERY. Another session holds a
 * write lock on coins_ledgers, so the listing of manual grants waits for as long as the lock
 * lasts. It goes through the real repository bean, so it also proves the cap is on its query
 * and that Spring translates the timeout.</p>
 */
class AnalyticQueryTimeoutMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    /** The default cap of AnalyticQueries. */
    private static final Duration CAP = Duration.ofSeconds(5);
    /** Far past the cap: without it the read would wait for the lock this long. */
    private static final Duration WITHOUT_CAP = Duration.ofSeconds(30);

    @Autowired
    private CoinGrantEntriesRepository repository;
    @Autowired
    private DataSource dataSource;

    @Test
    void aListingThatCannotFinishIsCutAtItsCap() throws SQLException {
        CoinGrantEntriesQuery everything = CoinGrantEntriesQuery.of(0, 10, null, null, CoinGrantEntriesFilter.NONE);
        try (Connection locker = dataSource.getConnection(); Statement statement = locker.createStatement()) {
            statement.execute("LOCK TABLES coins_ledgers WRITE");
            try {
                long start = System.nanoTime();
                RuntimeException failure = assertThrows(RuntimeException.class,
                        () -> repository.count(TestOrganizations.TEST_ORGANIZATION_ID, everything));
                Duration waited = Duration.ofNanos(System.nanoTime() - start);

                assertInstanceOf(QueryTimeoutException.class, failure, "the handler answers only this: " + failure);
                assertTrue(waited.compareTo(CAP.minusSeconds(1)) >= 0 && waited.compareTo(WITHOUT_CAP) < 0,
                        "cut after " + waited.toMillis() + " ms");
            } finally {
                statement.execute("UNLOCK TABLES");
            }
        }
    }
}
