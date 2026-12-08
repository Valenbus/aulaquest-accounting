package ar.edu.utn.frc.tup.p4.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.lifeholds.LifeHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldQueryService;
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

import java.util.UUID;

import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The life hold lookup behind the real security chain: only an internal service (role MS)
 * reaches it, never a person. The use case is mocked; its mapping has its own test.
 * Person 5's inventory is mocked only because the rest of the module needs it to start.
 */
@SpringBootTest(properties = {"app.lifeholds.enabled=true", "app.lives.writer.enabled=true"})
class LifeHoldQueryControllerSecurityTest {

    private static final String BASE = "/api/accounting/life-holds/";
    private static final UUID HOLD = UUID.fromString("33333333-3333-3333-3333-333333333333");

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private LifeHoldQueryService lifeHolds;
    @MockitoBean
    private InventoryItemService inventory;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void anInternalServiceGetsTheStateAndChallenge() throws Exception {
        when(lifeHolds.getLifeHold(HOLD)).thenReturn(new LifeHoldStatusResponse(HOLD, "chl-450",
                LifeHoldStatus.PENDING, null));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.life_hold_id").value(HOLD.toString()))
                .andExpect(jsonPath("$.challenge_id").value("chl-450"))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.expires_at").doesNotExist())
                .andExpect(jsonPath("$.expiresAt").doesNotExist())
                .andExpect(jsonPath("$.release_reason").isEmpty())
                .andExpect(jsonPath("$.account_id").doesNotExist())
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.student_id").doesNotExist());
    }

    @Test
    void aReleasedHoldShowsItsReleaseReason() throws Exception {
        when(lifeHolds.getLifeHold(HOLD)).thenReturn(new LifeHoldStatusResponse(HOLD, "chl-450",
                LifeHoldStatus.RELEASED, LifeHoldReleaseReason.CHALLENGE_ABORTED));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.release_reason").value("CHALLENGE_ABORTED"));
    }

    @Test
    void aMissingHoldIsNotFound() throws Exception {
        when(lifeHolds.getLifeHold(HOLD)).thenThrow(new LifeHoldNotFoundException(HOLD));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("LIFE_HOLD_NOT_FOUND"));
    }

    @Test
    void aMalformedIdentifierIsABadRequest() throws Exception {
        mvc.perform(asService(BASE + "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(lifeHolds);
    }

    @Test
    void peopleAreRejectedWhateverTheirRole() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR", "ADMIN"}) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000c1", role, BASE + HOLD)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(lifeHolds);
    }

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(get(BASE + HOLD)).andExpect(status().isUnauthorized());
        verifyNoInteractions(lifeHolds);
    }

    @Test
    void aServiceWithoutTheMsScopeIsNotAnIdentity() throws Exception {
        mvc.perform(get(BASE + HOLD).header("X-Principal-Type", "service").header("X-Service-Id", "motor").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "challenges.read"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(lifeHolds);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String path) {
        return get(path).header("X-Principal-Type", "service").header("X-Service-Id", "motor").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.account.read");
    }
}
