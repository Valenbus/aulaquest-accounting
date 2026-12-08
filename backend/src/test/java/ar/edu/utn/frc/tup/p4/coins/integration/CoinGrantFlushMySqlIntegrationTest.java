package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantCommand;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import ar.edu.utn.frc.tup.p4.services.impl.coins.CoinGrantWriter;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

/**
 * Flushes of a manual grant against MySQL (#520, COIN-02). A grant over N students flushes N + 3
 * times: one per ledger entry and one for every balance, never one per balance. If the balances go
 * back to one flush each (the #558 clash), {@link #everyBalanceIsSavedWithOneFlush} fails.
 *
 * <p>{@link #measure} also times how long the accounts stay locked: the numbers behind the default
 * max-students of #543, which this test lifts to 1000. It takes about a minute, so it only runs on
 * demand: {@code ./mvnw test -Dtest=CoinGrantFlushMySqlIntegrationTest -DcoinGrantMeasure=true}.
 */
@TestPropertySource(properties = {"app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE,SELECTED,ALL_ACTIVE",
    "app.coins.grant.max-students=1000", "spring.jpa.properties.hibernate.generate_statistics=true"})
@MockitoBean(types = {CoinGrantService.class, CoinGrantOrganizationService.class, CourseBalanceService.class})
@MockitoBean(types = CoinGrantLimits.class)
class CoinGrantFlushMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final int FLUSHES_OUTSIDE_THE_LOOP = 3;
    private static final Logger LOG = LoggerFactory.getLogger(CoinGrantFlushMySqlIntegrationTest.class);

    @Autowired
    private CoinGrantWriter writer;
    @Autowired
    private CoinGrantLimits limits;
    @Autowired
    private EntityManagerFactory emf;

    @Test
    void everyBalanceIsSavedWithOneFlush() {
        when(limits.maxAmount()).thenReturn(new BigDecimal("1000000"));

        String cohort = UUID.randomUUID().toString();
        CoinGrantCommand command = command(cohort, students(cohort, 5));
        // Nothing else runs here: the probe of measure() commits its own transactions.
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        try (OrganizationContext.Scope ignored = OrganizationContext.open(TestOrganizations.TEST_ORGANIZATION_ID)) {
            writer.apply(command);
        }

        assertThat(stats.getFlushCount()).isEqualTo(5 + FLUSHES_OUTSIDE_THE_LOOP);
    }

    @Test
    @EnabledIfSystemProperty(named = "coinGrantMeasure", matches = "true")
    void measure() throws Exception {
        when(limits.maxAmount()).thenReturn(new BigDecimal("1000000"));
        for (int n : new int[] {50, 200, 500, 1000}) {
            run(n);
        }
    }

    private List<String> students(String cohort, int n) {
        List<String> students = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            String student = UUID.randomUUID().toString();
            createAccount(student, cohort);
            students.add(student);
        }
        return students;
    }

    private static CoinGrantCommand command(String cohort, List<String> students) {
        return new CoinGrantCommand(UUID.randomUUID(), cohort, CoinGrantOperation.CREDIT,
                BigDecimal.TEN, "medicion", CoinGrantTarget.SELECTED, students, UUID.fromString(USER),
                ActorRole.PROFESSOR);
    }

    private void run(int n) throws Exception {
        String cohort = UUID.randomUUID().toString();
        List<String> students = students(cohort, n);
        // The account locked first (lowest id) waits the longest for the commit.
        String firstLocked = jdbcTemplate.queryForObject(
                "SELECT MIN(id) FROM student_accounts WHERE course_cohort_id = ?", String.class, cohort);
        Statistics stats = emf.unwrap(SessionFactory.class).getStatistics();
        stats.clear();
        CoinGrantCommand command = command(cohort, students);
        long start = System.nanoTime();
        CompletableFuture<Void> grant = CompletableFuture.runAsync(() -> {
            try (OrganizationContext.Scope ignored = OrganizationContext.open(
                    TestOrganizations.TEST_ORGANIZATION_ID)) {
                writer.apply(command);
            }
        });
        // Polls with NOWAIT until the grant holds the first account, then waits for it like a hold would.
        long lockedAt = 0;
        while (!grant.isDone()) {
            try {
                transactionTemplate.executeWithoutResult(status -> jdbcTemplate.queryForObject(
                        "SELECT id FROM student_accounts WHERE id = ? FOR UPDATE NOWAIT", String.class, firstLocked));
                Thread.sleep(10);
            } catch (RuntimeException locked) {
                lockedAt = System.nanoTime();
                break;
            }
        }
        String probe;
        long probeStart = System.nanoTime();
        try {
            transactionTemplate.executeWithoutResult(status -> jdbcTemplate.queryForObject(
                    "SELECT id FROM student_accounts WHERE id = ? FOR UPDATE", String.class, firstLocked));
            probe = "waited " + (System.nanoTime() - probeStart) / 1_000_000 + " ms";
        } catch (RuntimeException failure) {
            probe = "FAILED after " + (System.nanoTime() - probeStart) / 1_000_000 + " ms: "
                    + NestedExceptionUtils.getMostSpecificCause(failure).getMessage();
        }
        long lookup = lockedAt == 0 ? -1 : (lockedAt - start) / 1_000_000;
        grant.get();
        long total = (System.nanoTime() - start) / 1_000_000;
        LOG.info("MEASURE n={} apply={} ms untilFirstLock={} ms flushes={} statements={} inserts={} updates={}"
                + " probe({})", n, total, lookup, stats.getFlushCount(), stats.getPrepareStatementCount(),
                stats.getEntityInsertCount(), stats.getEntityUpdateCount(), probe);
    }
}
