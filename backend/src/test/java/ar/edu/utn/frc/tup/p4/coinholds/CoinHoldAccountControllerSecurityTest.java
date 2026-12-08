package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldView;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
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

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The active coin holds routes behind the real security chain: /me only for a student,
 * the explicit route only for an administrator. The use case is mocked; it has its own test.
 */
@SpringBootTest(properties = "app.holds.queries.enabled=true")
class CoinHoldAccountControllerSecurityTest {

    private static final String COURSE = "course-1";
    private static final String OWN = "/api/accounting/courses/" + COURSE + "/accounts/me/coin-holds";
    private static final String OF_STUDENT = "/api/accounting/courses/" + COURSE + "/accounts/stu-2/coin-holds";
    private static final String ISO_INSTANT = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";
    private static final UUID HOLD = UUID.fromString("44444444-4444-4444-4444-444444444444");

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private CoinHoldQueryService coinHolds;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aStudentGetsTheirActiveHoldsWithoutAccountData() throws Exception {
        when(coinHolds.getMyActiveHolds(COURSE)).thenReturn(oneHold());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", OWN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(1))
                .andExpect(jsonPath("$.active_holds[0].hold_id").value(HOLD.toString()))
                .andExpect(jsonPath("$.active_holds[0].order_id").value("ord-77"))
                .andExpect(jsonPath("$.active_holds[0].order_type").value("AUCTION_BID"))
                .andExpect(jsonPath("$.active_holds[0].amount").value(1800.0))
                .andExpect(jsonPath("$.active_holds[0].expires_at").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.active_holds[0].status").doesNotExist())
                .andExpect(jsonPath("$.active_holds[0].account_id").doesNotExist())
                .andExpect(jsonPath("$.active_holds[0].student_id").doesNotExist());
    }

    @Test
    void meIgnoresAStudentIdSentByTheClient() throws Exception {
        when(coinHolds.getMyActiveHolds(COURSE)).thenReturn(ActiveCoinHoldsResponse.empty());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", OWN).param("studentId", "stu-2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds.length()").value(0));
        verify(coinHolds).getMyActiveHolds(COURSE);
        verify(coinHolds, never()).getActiveHolds(anyString(), anyString());
    }

    @Test
    void anAdminGetsAnyStudentsActiveHolds() throws Exception {
        when(coinHolds.getActiveHolds("stu-2", COURSE)).thenReturn(oneHold());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", OF_STUDENT))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.active_holds[0].hold_id").value(HOLD.toString()));
    }

    @Test
    void onlyAStudentReachesMe() throws Exception {
        for (String role : new String[] {"ADMIN", "PROFESOR"}) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000c1", role, OWN)).andExpect(status().isForbidden());
        }
        mvc.perform(asService(OWN)).andExpect(status().isForbidden());
        verifyNoInteractions(coinHolds);
    }

    @Test
    void onlyAnAdminReachesAnotherStudent() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR"}) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", role, OF_STUDENT)).andExpect(status().isForbidden());
        }
        mvc.perform(asService(OF_STUDENT)).andExpect(status().isForbidden());
        verifyNoInteractions(coinHolds);
    }

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(get(OWN)).andExpect(status().isUnauthorized());
        mvc.perform(get(OF_STUDENT)).andExpect(status().isUnauthorized());
        verifyNoInteractions(coinHolds);
    }

    private static ActiveCoinHoldsResponse oneHold() {
        return new ActiveCoinHoldsResponse(List.of(new ActiveCoinHoldView(HOLD, "ord-77", HoldOrderType.AUCTION_BID,
                new BigDecimal("1800.00"), Instant.parse("2026-10-03T18:30:00Z"))));
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String path) {
        return get(path).header("X-Principal-Type", "service").header("X-Service-Id", "market").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS");
    }
}
