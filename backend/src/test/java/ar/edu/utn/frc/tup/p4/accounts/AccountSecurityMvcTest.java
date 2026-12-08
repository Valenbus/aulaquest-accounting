package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingAccountPage;
import ar.edu.utn.frc.tup.p4.dtos.accounts.RankingPageQuery;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.accounts.queries-enabled=true")
class AccountSecurityMvcTest {
    private static final String BASE = "/api/accounting/courses/cohort-1/accounts";

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private AccountQueryService accounts;
    @MockitoBean
    private CourseAuthorizationPort courses;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void anonymousAccessIsRejected() throws Exception {
        mvc.perform(get(BASE + "/me")).andExpect(status().isUnauthorized());
        verifyNoInteractions(accounts);
    }

    @Test
    void gatewayStudentCanReadOwnRouteButNotStaffRoute() throws Exception {
        when(accounts.getMyState("cohort-1")).thenReturn(state());
        mvc.perform(get(BASE + "/me")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk());
        mvc.perform(get(BASE + "/00000000-0000-4000-8000-0000000000a1")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isForbidden());
    }

    @Test
    void gatewayProfessorCanReachStaffRoute() throws Exception {
        when(accounts.getStateForStaff(new ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey("00000000-0000-4000-8000-0000000000a1", "cohort-1")))
                .thenReturn(state());
        mvc.perform(get(BASE + "/00000000-0000-4000-8000-0000000000a1")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000b1")
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isOk());
    }

    @Test
    void rankingSummaryIsOnlyForServiceCalls() throws Exception {
        when(accounts.getRankingSummary("cohort-1", new RankingPageQuery(0, 500)))
                .thenReturn(new RankingAccountPage(List.of(), 0, 500, false));
        mvc.perform(get(BASE)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "MS,accounting.account.read"))
                .andExpect(status().isOk());
        for (String role : List.of("ALUMNO", "PROFESOR", "ADMIN")) {
            mvc.perform(get(BASE)
                            .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                            .header("X-User-Id", "00000000-0000-4000-8000-0000000000c1")
                            .header("X-User-Roles", role))
                    .andExpect(status().isForbidden());
        }
        // Un servicio sin el scope MS no queda autenticado.
        mvc.perform(get(BASE)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "ranking-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "ranking.read"))
                .andExpect(status().isUnauthorized());
        verify(accounts, times(1)).getRankingSummary("cohort-1", new RankingPageQuery(0, 500));
    }

    @Test
    void thePublicDetailIsForServicesOnlyEvenForAnAdministrator() throws Exception {
        mvc.perform(get(BASE + "/student-1/public-detail")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000ad")
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(accounts);
    }

    @Test
    void aServiceWithoutTheAccountReadScopeHasNoPublicDetail() throws Exception {
        mvc.perform(get(BASE + "/student-1/public-detail")
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "roadmap-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "MS"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(accounts);
    }

    private AccountStateResponse state() {
        return new AccountStateResponse(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, 2, 3, 0, 0, true);
    }
}
