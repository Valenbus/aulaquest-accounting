package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseMembershipResponse;
import ar.edu.utn.frc.tup.p4.exceptions.gateway.GatewayCallException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.AccountValues;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.gateway.GatewayClient;
import ar.edu.utn.frc.tup.p4.services.gateway.ServiceTarget;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.math.BigDecimal;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** HTTP authorization through the real account use case and Courses adapter. */
@SpringBootTest(properties = {
        "app.accounts.queries-enabled=true",
        // Each test stubs Courses on its own: no PAR-12 reused between them.
        "app.lives.course-parameters.cache-ttl=PT0S"
})
@AutoConfigureMockMvc
class AccountCourseAuthorizationMvcTest {
    private static final String COHORT = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa";
    private static final String STUDENT = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb";
    private static final String GESTOR = "cccccccc-cccc-4ccc-8ccc-cccccccccccc";
    private static final String ROUTE = "/api/accounting/courses/{courseId}/accounts";
    private static final String MEMBERSHIP =
            "/api/course/course-cohorts/{id}/membership?user_id={userId}&organization_id={organizationId}";
    private static final String COHORT_PATH =
            "/api/course/course-cohorts/{id}?organization_id={organizationId}";
    private static final String PARAMETERS_PATH =
            "/api/course/course-cohorts/{courseCohortId}/parameters/{key}?organization_id={organizationId}";

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private GatewayClient gateway;

    @MockitoBean
    private StudentAccountRepository accounts;

    @BeforeEach
    void coursesAnswersTheCohortLives() {
        when(gateway.get(ServiceTarget.COURSE_PARAMETERS, PARAMETERS_PATH, String.class, COHORT, "PAR-12", TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn("{\"course_cohort_id\":\"" + COHORT + "\",\"key\":\"PAR-12\","
                        + "\"value\":{\"initial_lives\":3,\"max_lives\":5},\"mode\":\"OVERRIDDEN\","
                        + "\"overridden\":true,\"configuration_revision\":2}");
    }

    @Test
    void maxLivesIsTheEffectiveValueOfTheCohortInCourses() throws Exception {
        readableStudentMembership();
        storedAccount();

        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.max_lives").value(5));
    }

    @Test
    void coursesParametersOutageReturnsServiceUnavailableWithoutAccountData() throws Exception {
        readableStudentMembership();
        storedAccount();
        when(gateway.get(ServiceTarget.COURSE_PARAMETERS, PARAMETERS_PATH, String.class, COHORT, "PAR-12", TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(failure(GatewayCallException.Reason.UNAVAILABLE));

        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("LIFE_PARAMETERS_UNAVAILABLE"))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
    }

    @Test
    void enrolledStudentReadsOwnAccount() throws Exception {
        readableStudentMembership();
        storedAccount();

        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(10));

        verify(accounts).findValues(new AccountKey(STUDENT, COHORT));
    }

    @Test
    void studentDeniedByCoursesGetsForbiddenWithoutAccountData() throws Exception {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, STUDENT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));

        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.total_balance").doesNotExist());

        verify(accounts).findByKey(new AccountKey(STUDENT, COHORT));
    }

    @Test
    void gestorWithoutCohortAssignmentGetsForbiddenEvenWithGlobalRole() throws Exception {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, GESTOR, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, null, false));

        mvc.perform(get(ROUTE + "/{studentId}", COHORT, STUDENT)
                        .header("X-Principal-Type", "user")
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", GESTOR)
                        .header("X-User-Roles", "GESTOR"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.total_balance").doesNotExist());

        verify(gateway).get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, GESTOR, TestOrganizations.TEST_ORGANIZATION_ID);
        verifyNoInteractions(accounts);
    }

    @Test
    void coursesOutageReturnsServiceUnavailableAndNextRequestChecksAgain() throws Exception {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, STUDENT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(failure(GatewayCallException.Reason.UNAVAILABLE))
                .thenReturn(new CourseMembershipResponse(COHORT, "STUDENT", true));
        storedAccount();

        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("DEPENDENCY_UNAVAILABLE"))
                .andExpect(jsonPath("$.total_balance").doesNotExist());
        mvc.perform(asStudent(get(ROUTE + "/me", COHORT)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_balance").value(10));

        verify(gateway, times(2)).get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, STUDENT, TestOrganizations.TEST_ORGANIZATION_ID);
    }

    @Test
    void rankingCoursesOutageReturnsServiceUnavailableWithoutAccountData() throws Exception {
        when(gateway.get(ServiceTarget.COURSES, COHORT_PATH, CourseCohortResponse.class, COHORT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenThrow(failure(GatewayCallException.Reason.UNAVAILABLE));

        mvc.perform(asRankingService(get(ROUTE, COHORT)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.error").value("DEPENDENCY_UNAVAILABLE"));

        verifyNoInteractions(accounts);
    }

    private void readableStudentMembership() {
        when(gateway.get(ServiceTarget.COURSES, MEMBERSHIP,
                CourseMembershipResponse.class, COHORT, STUDENT, TestOrganizations.TEST_ORGANIZATION_ID))
                .thenReturn(new CourseMembershipResponse(COHORT, "STUDENT", true));
    }

    private void storedAccount() {
        when(accounts.findValues(new AccountKey(STUDENT, COHORT)))
                .thenReturn(Optional.of(new AccountValues(new BigDecimal("10.00"), BigDecimal.ZERO,
                        3, 0, 0, true)));
    }

    private MockHttpServletRequestBuilder asStudent(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-User-Id", STUDENT).header("X-User-Roles", "ALUMNO");
    }

    private MockHttpServletRequestBuilder asRankingService(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "service")
                .header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.account.read")
                .param("organization_id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private GatewayCallException failure(GatewayCallException.Reason reason) {
        return new GatewayCallException(new GatewayCallException.Details(reason, "Courses", "GET membership",
                null, "test failure"), null);
    }
}
