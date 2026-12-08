package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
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
import java.util.UUID;

import static org.hamcrest.Matchers.matchesPattern;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The coin hold lookup behind the real security chain: only an internal service that carries
 * the role MS and the accounting.account.read scope reaches it, never a person. The use case
 * is mocked; its mapping has its own test.
 */
@SpringBootTest(properties = "app.holds.queries.enabled=true")
class CoinHoldQueryControllerSecurityTest {

    private static final String BASE = "/api/accounting/holds/";
    private static final String ISO_INSTANT = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";
    private static final UUID HOLD = UUID.fromString("44444444-4444-4444-4444-444444444444");
    private static final Instant EXPIRES = Instant.parse("2026-10-03T18:30:00Z");
    private static final String BY_ORDER = "/api/accounting/holds";
    private static final String STUDENT = "student-77";
    private static final String COURSE = "course-77";
    private static final String ORDER = "55555555-5555-4555-8555-555555555555";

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
    void anInternalServiceGetsAPendingHoldWithItsOwnerButNotTheAccountId() throws Exception {
        when(coinHolds.getHold(HOLD)).thenReturn(hold(HoldStatus.PENDING, null));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(HOLD.toString()))
                .andExpect(jsonPath("$.order_id").value("ord-77"))
                .andExpect(jsonPath("$.order_type").value("DIRECT_PURCHASE"))
                .andExpect(jsonPath("$.amount").value(150.5))
                .andExpect(jsonPath("$.status").value("PENDING"))
                .andExpect(jsonPath("$.expires_at").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.release_reason").isEmpty())
                .andExpect(jsonPath("$.account_id").doesNotExist())
                .andExpect(jsonPath("$.accountId").doesNotExist())
                .andExpect(jsonPath("$.organization_id").value(TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(jsonPath("$.student_id").value(STUDENT))
                .andExpect(jsonPath("$.course_id").value(COURSE))
                .andExpect(jsonPath("$.offer_id").value("1234"))
                .andExpect(jsonPath("$.credits_quantity").value(50))
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.courseId").doesNotExist());
    }

    @Test
    void anInternalServiceFindsTheHoldOfAnOrder() throws Exception {
        when(coinHolds.getHoldByOrder(STUDENT, COURSE, ORDER)).thenReturn(hold(HoldStatus.COMMITTED, null));

        mvc.perform(asService(BY_ORDER).queryParam("course_id", COURSE).queryParam("student_id", STUDENT)
                        .queryParam("order_id", ORDER))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(HOLD.toString()))
                .andExpect(jsonPath("$.status").value("COMMITTED"))
                .andExpect(jsonPath("$.offer_id").value("1234"));
    }

    @Test
    void anOrderWithoutHoldIsNotFound() throws Exception {
        when(coinHolds.getHoldByOrder(STUDENT, COURSE, ORDER)).thenThrow(HoldNotFoundException.forOrder());

        mvc.perform(asService(BY_ORDER).queryParam("course_id", COURSE).queryParam("student_id", STUDENT)
                        .queryParam("order_id", ORDER))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
    }

    @Test
    void theLookupByOrderNeedsTheThreeParameters() throws Exception {
        mvc.perform(asService(BY_ORDER).queryParam("course_id", COURSE).queryParam("order_id", ORDER))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(coinHolds);
    }

    @Test
    void peopleCannotLookUpTheHoldOfAnOrder() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000c1", "ADMIN", BY_ORDER)
                        .queryParam("course_id", COURSE).queryParam("student_id", STUDENT).queryParam("order_id", ORDER))
                .andExpect(status().isForbidden());
        verifyNoInteractions(coinHolds);
    }

    @Test
    void aCommittedHoldHasNoReleaseReason() throws Exception {
        when(coinHolds.getHold(HOLD)).thenReturn(hold(HoldStatus.COMMITTED, null));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMMITTED"))
                .andExpect(jsonPath("$.release_reason").isEmpty());
    }

    @Test
    void aReleasedHoldShowsItsReleaseReason() throws Exception {
        when(coinHolds.getHold(HOLD)).thenReturn(hold(HoldStatus.RELEASED, HoldReleaseReason.TTL_EXPIRED));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RELEASED"))
                .andExpect(jsonPath("$.release_reason").value("TTL_EXPIRED"));
    }

    @Test
    void aMissingHoldIsNotFound() throws Exception {
        when(coinHolds.getHold(HOLD)).thenThrow(new HoldNotFoundException(HOLD));

        mvc.perform(asService(BASE + HOLD))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("HOLD_NOT_FOUND"));
    }

    @Test
    void aMalformedIdentifierIsABadRequest() throws Exception {
        mvc.perform(asService(BASE + "not-a-uuid"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_PARAMETER"));
        verifyNoInteractions(coinHolds);
    }

    @Test
    void peopleAreRejectedWhateverTheirRole() throws Exception {
        for (String role : new String[] {"ALUMNO", "PROFESOR", "ADMIN"}) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000c1", role, BASE + HOLD)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(coinHolds);
    }

    @Test
    void anAnonymousCallerIsRejected() throws Exception {
        mvc.perform(get(BASE + HOLD)).andExpect(status().isUnauthorized());
        verifyNoInteractions(coinHolds);
    }

    @Test
    void aServiceWithoutTheReadScopeIsForbidden() throws Exception {
        mvc.perform(get(BASE + HOLD).header("X-Principal-Type", "service").header("X-Service-Id", "market").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "MS"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        verifyNoInteractions(coinHolds);
    }

    @Test
    void aServiceWithoutTheMsScopeIsNotAnIdentity() throws Exception {
        mvc.perform(get(BASE + HOLD).header("X-Principal-Type", "service").header("X-Service-Id", "market").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "accounting.account.read"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(coinHolds);
    }

    private static CoinHoldStatusResponse hold(HoldStatus status, HoldReleaseReason reason) {
        return new CoinHoldStatusResponse(HOLD, "ord-77", HoldOrderType.DIRECT_PURCHASE,
                new BigDecimal("150.50"), status, EXPIRES, reason, TestOrganizations.TEST_ORGANIZATION_ID,
                STUDENT, COURSE, "1234", 50);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asService(String path) {
        return get(path).header("X-Principal-Type", "service").header("X-Service-Id", "market").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS,accounting.account.read");
    }
}
