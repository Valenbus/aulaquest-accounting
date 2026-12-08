package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;

import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountSummary;
import ar.edu.utn.frc.tup.p4.mapper.accounts.AccountResponseMapper;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Medicion del ranking paginado (Sprint 3, M2), contra el MySQL de
 * Testcontainers. No es un test del build: el nombre no termina en Test, asi
 * que el verify no la corre. Se corre a mano:
 *
 * <pre>./mvnw test -Dtest=RankingSummaryBenchmark -Dbenchmark.cohorts=120,1000,5000 -Djacoco.skip=true</pre>
 *
 * <p>Mide lo mismo que RankingSummaryPerformanceIntegrationTest, el repositorio mas el mapper,
 * que es todo el acceso a la base del caso de uso. "Antes" es la consulta de antes de la #271:
 * la misma proyeccion y el mismo orden, sin LIMIT ni OFFSET. "Despues" es la primera pagina
 * por defecto (500), la ultima pagina, y leer todas las paginas de 500 como hace Roadmap.
 * Por cada caso anota la mediana de 7 corridas en target/benchmark/ranking-summary.txt.
 * El resultado se escribe en docs/observability/metrics.md, seccion "Ranking paginado".</p>
 */
class RankingSummaryBenchmark extends AbstractMySqlIntegrationTest {

    /** El log de los tests no muestra INFO: el resultado va a un archivo. */
    private static final Path RESULTS = Path.of("target", "benchmark", "ranking-summary.txt");
    private static final String USER = "11111111-1111-1111-1111-111111111111";
    private static final int PAGE_SIZE = 500;
    private static final int NOISE_COHORTS = 5;
    private static final int NOISE_SIZE = 1000;
    private static final int WARMUP = 3;
    private static final int RUNS = 7;

    @Autowired
    private StudentAccountRepository repository;
    @Autowired
    private AccountResponseMapper mapper;
    @Autowired
    private EntityManager entityManager;
    @Autowired
    private TransactionTemplate transaction;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<String> createdCohorts = new ArrayList<>();

    /** Exclusivo de la medicion: la aplicacion nunca borra cuentas. */
    @AfterEach
    void deleteCreatedData() {
        for (String cohort : createdCohorts) {
            jdbc.update("DELETE FROM student_accounts WHERE course_cohort_id = ?", cohort);
        }
        createdCohorts.clear();
    }

    @Test
    void measureRankingBeforeAndAfterPagination() throws IOException {
        int[] sizes = Arrays.stream(System.getProperty("benchmark.cohorts", "120,1000,5000").split(","))
                .map(String::trim).mapToInt(Integer::parseInt).toArray();
        for (int i = 0; i < NOISE_COHORTS; i++) {
            cohortWithAccounts(NOISE_SIZE);
        }
        write(Instant.now() + " page size " + PAGE_SIZE + ", " + NOISE_COHORTS + " other cohorts of " + NOISE_SIZE
                + ", median of " + RUNS + " runs");
        for (int size : sizes) {
            String cohort = cohortWithAccounts(size);
            jdbc.execute("ANALYZE TABLE student_accounts");
            int lastPage = (size - 1) / PAGE_SIZE;
            measure(size, "before: whole cohort, 1 query", () -> unbounded(cohort).size(), size);
            measure(size, "after: first page", () -> page(cohort, 0).size(), Math.min(size, PAGE_SIZE));
            measure(size, "after: last page (" + (lastPage + 1) + ")", () -> page(cohort, lastPage).size(),
                    size - lastPage * PAGE_SIZE);
            measure(size, "after: all " + (lastPage + 1) + " pages", () -> allPages(cohort), size);
        }
    }

    private void measure(int size, String label, Supplier<Integer> read, int expectedRows) throws IOException {
        for (int i = 0; i < WARMUP; i++) {
            assertEquals(expectedRows, read.get());
        }
        long[] nanos = new long[RUNS];
        for (int run = 0; run < RUNS; run++) {
            long start = System.nanoTime();
            assertEquals(expectedRows, read.get());
            nanos[run] = System.nanoTime() - start;
        }
        Arrays.sort(nanos);
        write(String.format(Locale.ROOT, "cohort %d, %s: %d rows, %.2f ms", size, label, expectedRows,
                nanos[RUNS / 2] / 1e6));
    }

    /** The query of findRankingValues before #271: same projection and order, no LIMIT. */
    private List<RankingAccountSummary> unbounded(String cohort) {
        return transaction.execute(status -> entityManager.createQuery(
                        "select new ar.edu.utn.frc.tup.p4.repositories.accounts.AccountRankingValues("
                                + "a.studentId, a.totalLivesLost) from StudentAccountEntity a "
                                + "where a.courseCohortId = :cohort and a.active = true order by a.id",
                        AccountRankingValues.class)
                .setParameter("cohort", cohort).getResultList().stream().map(mapper::ranking).toList());
    }

    /** One page the way AccountQueryServiceImpl reads it: size + 1 rows, the extra one only for has_next. */
    private List<RankingAccountSummary> page(String cohort, int page) {
        return transaction.execute(status -> {
            List<AccountRankingValues> rows = repository.findRankingValues(cohort, page, PAGE_SIZE);
            return rows.subList(0, Math.min(rows.size(), PAGE_SIZE)).stream().map(mapper::ranking).toList();
        });
    }

    /** Every page until has_next is false, one request per page, the way Roadmap builds the whole ranking. */
    private int allPages(String cohort) {
        int total = 0;
        int page = 0;
        boolean hasNext = true;
        while (hasNext) {
            int current = page;
            List<AccountRankingValues> rows = transaction.execute(status ->
                    repository.findRankingValues(cohort, current, PAGE_SIZE));
            hasNext = rows.size() > PAGE_SIZE;
            total += rows.subList(0, Math.min(rows.size(), PAGE_SIZE)).stream().map(mapper::ranking).toList().size();
            page++;
        }
        return total;
    }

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

    private static void write(String line) throws IOException {
        Files.createDirectories(RESULTS.getParent());
        Files.writeString(RESULTS, line + System.lineSeparator(), StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        System.out.println("BENCHMARK " + line);
    }
}
