package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import java.math.BigDecimal;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.accounts.queries-enabled=true")
class AccountGestorSecurityMvcTest {
    private static final String PATH = "/api/accounting/courses/cohort-1/accounts/student-1";
    private static final String USER_ID = "00000000-0000-4000-8000-0000000000b1";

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
    void gestorReachesStaffRouteButStudentDoesNot() throws Exception {
        AccountKey key = new AccountKey("student-1", "cohort-1");
        when(accounts.getStateForStaff(key)).thenReturn(new AccountStateResponse(BigDecimal.ZERO,
                BigDecimal.ZERO, BigDecimal.ZERO, 2, 3, 0, 0, true));
        mvc.perform(get(PATH)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER_ID)
                        .header("X-User-Roles", "GESTOR"))
                .andExpect(status().isOk());
        verify(accounts).getStateForStaff(key);

        mvc.perform(get(PATH)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER_ID)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(courses);
    }
}
