package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseAccessScope;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.support.TransactionTemplate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static ar.edu.utn.frc.tup.p4.support.AccountState.entityOf;

/**
 * G12-HU14 de punta a punta: el insumo de vidas perdidas para el ranking, con los
 * headers del Gateway, la seguridad real y MySQL real. Cursos (capa 2) se simula
 * para aislar esta integración de la disponibilidad externa.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = "app.accounts.queries-enabled=true")
class RankingSummaryIntegrationTest extends AbstractMySqlIntegrationTest {

    private static final String ROUTE = "/api/accounting/courses/{courseId}/accounts";
    private static final String USER = "3f1c2b7a-9d4e-4c61-8a2b-5e6f7a8b9c0d";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private AccountAccessService accounts;
    @Autowired
    private TransactionTemplate transactionTemplate;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @MockitoBean
    private CourseAuthorizationPort courses;

    private final List<UUID> createdAccounts = new ArrayList<>();

    @BeforeEach
    void coursesConfirmRankingAccess() {
        when(courses.hasAccess(any(), anyString(), eq(CourseAccessScope.RANKING_READ))).thenReturn(true);
    }

    @AfterEach
    void deleteCreatedData() {
        // Exclusivo del fixture: la aplicacion nunca borra cuentas.
        for (UUID id : createdAccounts) {
            jdbcTemplate.update("DELETE FROM student_accounts WHERE id = ?", id.toString());
        }
        createdAccounts.clear();
    }

    private void enroll(AccountKey key, int totalLivesLost) {
        UUID accountId = transactionTemplate.execute(status -> {
            StudentAccount account = accounts.create(key, UUID.randomUUID().toString(), USER);
            entityOf(account).setTotalLivesLost(totalLivesLost);
            accounts.saveLocked(account);
            return account.getAccountId();
        });
        createdAccounts.add(accountId);
    }

    private void deactivate(AccountKey key, AccountDeletionReason reason) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockByKey(key);
            account.deactivate(reason, Instant.parse("2026-10-07T12:00:00Z"));
            accounts.saveLocked(account);
        });
    }

    private void reactivate(AccountKey key) {
        transactionTemplate.executeWithoutResult(status -> {
            StudentAccount account = accounts.lockByKey(key);
            account.reactivate(UUID.randomUUID().toString());
            accounts.saveLocked(account);
        });
    }

    private static MockHttpServletRequestBuilder asRankingService(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "service").header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.account.read");
    }

    @Test
    @DisplayName("Una fila por alumno del curso con totalLivesLost y neverLostALife, sin mezclar otros cursos")
    void oneRowPerStudentWithCorrectValues() throws Exception {
        String course = UUID.randomUUID().toString();
        AccountKey neverLost = new AccountKey(UUID.randomUUID().toString(), course);
        AccountKey lostThree = new AccountKey(UUID.randomUUID().toString(), course);
        enroll(neverLost, 0);
        enroll(lostThree, 3);
        enroll(new AccountKey(UUID.randomUUID().toString(), UUID.randomUUID().toString()), 5);

        mockMvc.perform(asRankingService(get(ROUTE, course)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].total_lives_lost", neverLost.studentId()).value(0))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].never_lost_a_life", neverLost.studentId()).value(true))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].total_lives_lost", lostThree.studentId()).value(3))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].never_lost_a_life", lostThree.studentId())
                        .value(false));
    }

    @Test
    @DisplayName("Un servicio de otra organizacion (por el header) no ve las cuentas del curso: lee un ranking vacio")
    void aServiceOfAnotherOrganizationReadsAnEmptyRanking() throws Exception {
        String course = UUID.randomUUID().toString();
        enroll(new AccountKey(UUID.randomUUID().toString(), course), 1);

        mockMvc.perform(get(ROUTE, course).header("X-Principal-Type", "service")
                        .header("X-Service-Id", "ranking-service").header("X-Service-Scopes", "MS,accounting.account.read")
                        .header("X-Organization-Id", TestOrganizations.OTHER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0));
        mockMvc.perform(asRankingService(get(ROUTE, course)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    @DisplayName("La query organization_id solo se compara con el header: otra organizacion es 403 y la misma pasa")
    void theQueryIsOnlyComparedWithTheHeader() throws Exception {
        String course = UUID.randomUUID().toString();
        enroll(new AccountKey(UUID.randomUUID().toString(), course), 1);

        mockMvc.perform(asRankingService(get(ROUTE, course).param("organization_id", TestOrganizations.OTHER)))
                .andExpect(status().isForbidden());
        mockMvc.perform(asRankingService(get(ROUTE, course).param("organization_id", TestOrganizations.TEST_ORGANIZATION_ID)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1));
    }

    @Test
    @DisplayName("El ranking omite bajas y archivadas, e incluye una cuenta reactivada")
    void rankingContainsOnlyActiveAccounts() throws Exception {
        String course = UUID.randomUUID().toString();
        AccountKey active = new AccountKey(UUID.randomUUID().toString(), course);
        AccountKey unenrolled = new AccountKey(UUID.randomUUID().toString(), course);
        AccountKey archived = new AccountKey(UUID.randomUUID().toString(), course);
        AccountKey reactivated = new AccountKey(UUID.randomUUID().toString(), course);
        enroll(active, 0);
        enroll(unenrolled, 1);
        enroll(archived, 2);
        enroll(reactivated, 3);
        deactivate(unenrolled, AccountDeletionReason.STUDENT_UNENROLLED);
        deactivate(archived, AccountDeletionReason.COURSE_ARCHIVED);
        deactivate(reactivated, AccountDeletionReason.STUDENT_UNENROLLED);
        reactivate(reactivated);

        mockMvc.perform(asRankingService(get(ROUTE, course)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(2))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].total_lives_lost", active.studentId()).value(0))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].total_lives_lost", reactivated.studentId()).value(3))
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].student_id", unenrolled.studentId()).isEmpty())
                .andExpect(jsonPath("$.content[?(@.student_id == '%s')].student_id", archived.studentId()).isEmpty());
    }

    @Test
    @DisplayName("Sin credencial de servicio se rechaza: persona 403, servicio sin MS 401, Cursos niega 403")
    void callsWithoutServiceCredentialAreRejected() throws Exception {
        String course = UUID.randomUUID().toString();
        enroll(new AccountKey(UUID.randomUUID().toString(), course), 2);

        mockMvc.perform(get(ROUTE, course).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(ROUTE, course).header("X-Principal-Type", "service")
                        .header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-Service-Scopes", "ranking.read"))
                .andExpect(status().isUnauthorized());
        mockMvc.perform(get(ROUTE, course)).andExpect(status().isUnauthorized());
        when(courses.hasAccess(any(), eq(course), eq(CourseAccessScope.RANKING_READ))).thenReturn(false);
        mockMvc.perform(asRankingService(get(ROUTE, course)))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("Un curso sin matriculados devuelve una pagina vacia")
    void courseWithoutAccountsReturnsEmptyList() throws Exception {
        mockMvc.perform(asRankingService(get(ROUTE, UUID.randomUUID().toString())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(0))
                .andExpect(jsonPath("$.has_next").value(false));
    }
}
