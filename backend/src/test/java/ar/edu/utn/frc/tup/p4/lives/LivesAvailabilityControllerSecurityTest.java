package ar.edu.utn.frc.tup.p4.lives;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.lives.LivesAvailabilityResponse;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.services.lives.LivesAvailabilityService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The lives availability read behind the real security chain: a service with
 * the account read scope, or an administrator, and nobody else. The use case is
 * mocked; what it reads has its own test.
 */
@SpringBootTest(properties = {"app.lives.availability.enabled=true"})
class LivesAvailabilityControllerSecurityTest {

    private static final String COURSE = "11111111-1111-1111-1111-111111111111";
    private static final String STUDENT = "22222222-2222-2222-2222-222222222222";
    private static final String PATH =
            "/api/accounting/courses/" + COURSE + "/accounts/" + STUDENT + "/lives-availability";
    private static final String ADMIN_ID = "00000000-0000-4000-8000-0000000000c1";
    private static final AccountKey KEY = new AccountKey(STUDENT, COURSE);

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private LivesAvailabilityService lives;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aServiceWithTheReadScopeGetsBothValuesInSnakeCase() throws Exception {
        when(lives.getAvailability(KEY)).thenReturn(new LivesAvailabilityResponse(2, 1));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(2))
                .andExpect(jsonPath("$.reserved_lives").value(1))
                // Una sola forma: las claves en camelCase no viajan.
                .andExpect(jsonPath("$.currentLives").doesNotExist())
                .andExpect(jsonPath("$.reservedLives").doesNotExist())
                // La resta la hace quien decide, y la cuenta no se expone.
                .andExpect(jsonPath("$.free_lives").doesNotExist())
                .andExpect(jsonPath("$.freeLives").doesNotExist())
                .andExpect(jsonPath("$.account_id").doesNotExist())
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.student_id").doesNotExist());
    }

    @Test
    void zeroLivesAndZeroReservedAreAnsweredAsZero() throws Exception {
        when(lives.getAvailability(KEY)).thenReturn(new LivesAvailabilityResponse(0, 0));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(0))
                .andExpect(jsonPath("$.reserved_lives").value(0));
    }

    @Test
    void anAdministratorAlsoReadsIt() throws Exception {
        when(lives.getAvailability(KEY)).thenReturn(new LivesAvailabilityResponse(3, 0));

        mvc.perform(asUser(ADMIN_ID, "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(3));
    }

    @Test
    void aStudentWithoutAnAccountInTheCohortIsNotFound() throws Exception {
        when(lives.getAvailability(KEY)).thenThrow(new AccountNotFoundException(STUDENT, COURSE));

        mvc.perform(asService("MS,accounting.account.read"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void aServiceWithoutTheReadScopeIsForbidden() throws Exception {
        mvc.perform(asService("MS"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        mvc.perform(asService("MS,accounting.reservation.write"))
                .andExpect(status().isForbidden());
        verifyNoInteractions(lives);
    }

    @Test
    void theOtherPeopleRolesAreForbidden() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR", "GESTOR"}) {
            mvc.perform(asUser(ADMIN_ID, role)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(lives);
    }

    @Test
    void anAnonymousCallerIsUnauthenticated() throws Exception {
        mvc.perform(get(PATH))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"));
        verifyNoInteractions(lives);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles) {
        return get(PATH).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId)
                .header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String scopes) {
        return get(PATH).header("X-Principal-Type", "service").header("X-Service-Id", "roadmap-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", scopes);
    }
}
