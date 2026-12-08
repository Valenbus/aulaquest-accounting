package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalanceStatus;
import ar.edu.utn.frc.tup.p4.dtos.coins.CourseBalancesQuery;
import ar.edu.utn.frc.tup.p4.repositories.coins.CourseBalancesRepository;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The coins of the accounts of a cohort against MySQL: by state, by student and inside the organization. */
class CourseBalancesRepositoryMySqlIntegrationTest extends AbstractMySqlIntegrationTest {
    private static final String USER = "11111111-1111-1111-1111-111111111111";

    @Autowired
    private CourseBalancesRepository repository;
    @Autowired
    private JdbcTemplate jdbc;

    private final List<UUID> accounts = new ArrayList<>();
    private String cohort;

    @BeforeEach
    void createAccounts() {
        cohort = UUID.randomUUID().toString();
        account(TestOrganizations.TEST_ORGANIZATION_ID, cohort, "a-student", "100.00", "30.00", true);
        account(TestOrganizations.TEST_ORGANIZATION_ID, cohort, "b-student", "-5.00", "0.00", true);
        account(TestOrganizations.TEST_ORGANIZATION_ID, cohort, "c-student", "70.00", "0.00", false);
        account(TestOrganizations.TEST_ORGANIZATION_ID, UUID.randomUUID().toString(), "a-student", "999.00", "0.00",
                true);
    }

    /** Fixture-only DELETE: the application never deletes accounts. */
    @AfterEach
    void deleteCreatedData() {
        accounts.forEach(id -> jdbc.update("DELETE FROM student_accounts WHERE id = ?", id.toString()));
        accounts.clear();
    }

    @Test
    void listsTheActiveAccountsOfTheCohortByStudentWithWhatIsAvailable() {
        List<CourseBalanceResponse> page = repository.findPage(cohort, CourseBalancesQuery.of(0, 100, null, null));

        assertEquals(List.of("a-student", "b-student"), page.stream().map(CourseBalanceResponse::studentId).toList());
        CourseBalanceResponse first = page.get(0);
        assertEquals(CourseBalanceStatus.ACTIVE, first.status());
        assertEquals(0, new BigDecimal("100.00").compareTo(first.totalBalance()));
        assertEquals(0, new BigDecimal("70.00").compareTo(first.availableBalance()));
        assertEquals(0, new BigDecimal("30.00").compareTo(first.reservedBalance()));
        assertEquals(0, new BigDecimal("-5.00").compareTo(page.get(1).availableBalance()));
        assertEquals(2, repository.count(cohort, CourseBalancesQuery.of(0, 100, null, null)));
    }

    @Test
    void filtersByStateAndByStudent() {
        assertEquals(List.of("c-student"), repository.findPage(cohort, CourseBalancesQuery.of(0, 100, null,
                "INACTIVE")).stream().map(CourseBalanceResponse::studentId).toList());
        assertEquals(1, repository.count(cohort, CourseBalancesQuery.of(0, 100, List.of("b-student"), null)));
        assertEquals(0, repository.count(cohort, CourseBalancesQuery.of(0, 100, List.of("c-student"), null)));
    }

    @Test
    void anotherOrganizationNeverSeesTheCohort() {
        try (OrganizationContext.Scope scope = OrganizationContext.open(TestOrganizations.OTHER)) {
            assertEquals(0, repository.count(cohort, CourseBalancesQuery.of(0, 100, null, null)));
            assertTrue(repository.findPage(cohort, CourseBalancesQuery.of(0, 100, null, null)).isEmpty());
        }
    }

    @SuppressWarnings("PMD.ExcessiveParameterList") // one parameter per column of the fixture
    private void account(String organization, String cohortId, String student, String total, String reserved,
                         boolean active) {
        UUID id = UUID.randomUUID();
        jdbc.update("INSERT INTO student_accounts (id, organization_id, student_id, course_cohort_id, enrollment_id,"
                        + " total_balance, reserved_balance, current_lives, total_lives_lost, is_active, created_user,"
                        + " last_updated_user) VALUES (?, ?, ?, ?, ?, ?, ?, 3, 0, ?, ?, ?)",
                id.toString(), organization, student, cohortId, UUID.randomUUID().toString(), new BigDecimal(total),
                new BigDecimal(reserved), active, USER, USER);
        accounts.add(id);
    }
}
