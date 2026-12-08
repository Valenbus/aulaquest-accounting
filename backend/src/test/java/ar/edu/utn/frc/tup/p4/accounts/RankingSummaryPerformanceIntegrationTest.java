package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.mapper.accounts.AccountResponseMapper;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * G12-HU14 T03: the ranking input of a large cohort is read in one query and fast.
 *
 * <p>Runs against real MySQL 8 because index choice and plan only exist there.
 * It measures the repository plus the mapper: the only database access of the use
 * case. The HTTP route (service calls only, hasRole('MS')) adds authorization and
 * serialization, which do not query the database; the Courses check of layer 2 is
 * a Gateway call that cannot be measured until its real adapter exists.</p>
 *
 * <p>The MySQL container is shared: the test deletes every row it created.</p>
 */
class RankingSummaryPerformanceIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    /** HU14 volume: a cohort with 120 students. */
    private static final int COHORT_SIZE = 120;
    /** Other cohorts in the same table, so the query has to filter instead of reading everything. */
    private static final int NOISE_COHORTS = 5;
    /** HU14 limit for the whole answer. */
    private static final Duration LIMIT = Duration.ofMillis(500);
    private static final int MEASURED_RUNS = 5;
    private static final String INDEX = "idx_student_accounts_course";

    @Autowired
    private StudentAccountRepository repository;

    @Autowired
    private AccountResponseMapper mapper;

    @Autowired
    private TransactionTemplate transaction;

    @Autowired
    private JdbcTemplate jdbc;

    private final List<String> createdCohorts = new ArrayList<>();

    /** Fixture-only DELETE: the application never deletes accounts. */
    @AfterEach
    void deleteCreatedData() {
        for (String cohort : createdCohorts) {
            jdbc.update("DELETE FROM student_accounts WHERE course_cohort_id = ?", cohort);
        }
        createdCohorts.clear();
    }

    /**
     * Benchmark, not a build check: wall-clock time on a loaded machine (the full verify runs
     * Testcontainers, Kafka and several Spring contexts at once) fails without any regression.
     * It runs only with -Dbenchmark=true; the build keeps rankingQueryUsesTheCohortIndexWithoutSorting,
     * which checks the plan that makes it fast (#530, TEST-07).
     */
    @Test
    @EnabledIfSystemProperty(named = "benchmark", matches = "true")
    void rankingOfA120StudentCohortAnswersUnder500Milliseconds() {
        String cohort = cohortWithAccounts(COHORT_SIZE);
        for (int i = 0; i < NOISE_COHORTS; i++) {
            cohortWithAccounts(COHORT_SIZE);
        }
        assertEquals(COHORT_SIZE, ranking(cohort).size(), "warm-up must already see the whole cohort");

        long worstNanos = 0;
        for (int run = 0; run < MEASURED_RUNS; run++) {
            long start = System.nanoTime();
            List<RankingAccountSummary> summaries = ranking(cohort);
            worstNanos = Math.max(worstNanos, System.nanoTime() - start);
            assertEquals(COHORT_SIZE, summaries.size());
        }

        Duration worst = Duration.ofNanos(worstNanos);
        assertTrue(worst.compareTo(LIMIT) < 0,
                "worst of " + MEASURED_RUNS + " runs took " + worst.toMillis() + " ms, limit is " + LIMIT.toMillis());
    }

    @Test
    void rankingQueryUsesTheCohortIndexWithoutSorting() {
        String cohort = cohortWithAccounts(COHORT_SIZE);
        for (int i = 0; i < NOISE_COHORTS; i++) {
            cohortWithAccounts(COHORT_SIZE);
        }
        jdbc.execute("ANALYZE TABLE student_accounts");

        // Same filter and order as JpaStudentAccountRepository.findRankingValues.
        Map<String, Object> plan = jdbc.queryForMap("EXPLAIN SELECT student_id, total_lives_lost"
                + " FROM student_accounts WHERE course_cohort_id = ? AND is_active = TRUE ORDER BY id", cohort);

        assertEquals(INDEX, plan.get("key"), "plan: " + plan);
        String extra = String.valueOf(plan.get("Extra"));
        assertFalse(extra.contains("filesort"), "InnoDB keeps the id inside the cohort index, plan: " + plan);
    }

    private List<RankingAccountSummary> ranking(String cohort) {
        return transaction.execute(status ->
                repository.findRankingValues(cohort, 0, 500).stream().map(mapper::ranking).toList());
    }

    /** Inserts one cohort; every fourth student never lost a life, the rest lost between 1 and 3. */
    private String cohortWithAccounts(int size) {
        String cohort = UUID.randomUUID().toString();
        createdCohorts.add(cohort);
        List<Object[]> rows = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            rows.add(new Object[] {UUID.randomUUID().toString(), UUID.randomUUID().toString(), cohort,
                    UUID.randomUUID().toString(), i % 4 == 0 ? 0 : i % 3 + 1, USER, USER});
        }
        jdbc.batchUpdate("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                + " total_lives_lost, created_user, last_updated_user) VALUES (?, '" + TestOrganizations.TEST_ORGANIZATION_ID + "', "
                    + "?, ?, ?, ?, ?, ?)", rows);
        return cohort;
    }
}
