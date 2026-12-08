package ar.edu.utn.frc.tup.p4.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.accounts.OrganizationAssertionMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CourseAuthorizationPort;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * A person without organization gets exactly the 404 of a route that does not exist:
 * the response never says that the resource is there. A service always brings the
 * organization in the Gateway header: without it, 403 organization-required; its
 * organization_id query is only compared (different, 403 organization-mismatch).
 */
@SpringBootTest(properties = "app.accounts.queries-enabled=true")
class OrganizationRequirementMvcTest {
    private static final String BASE = "/api/accounting/courses/cohort-1/accounts";
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000a1";
    private static final String REQUEST_ID = "req-organization-404";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private MeterRegistry registry;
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
    void aPersonWithoutOrganizationGetsTheSame404AsARouteThatDoesNotExist() throws Exception {
        JsonNode withoutOrganization = notFoundBody(student(get(BASE + "/me")));
        JsonNode missingRoute = notFoundBody(student(get("/api/accounting/route-that-does-not-exist"))
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID));

        assertEquals(missingRoute.path("error").asText(), withoutOrganization.path("error").asText());
        assertEquals(missingRoute.path("code").asText(), withoutOrganization.path("code").asText());
        assertEquals(missingRoute.path("type").asText(), withoutOrganization.path("type").asText());
        assertEquals(missingRoute.path("message").asText(), withoutOrganization.path("message").asText());
        assertEquals(missingRoute.path("request_id"), withoutOrganization.path("request_id"));
        verifyNoInteractions(accounts);
    }

    @Test
    void aMalformedOrganizationIsNeverTup() throws Exception {
        notFoundBody(student(get(BASE + "/me")).header("X-Organization-Id", "tup"));
        verifyNoInteractions(accounts);
    }

    @Test
    void aPersonOfAnOrganizationReachesTheHandler() throws Exception {
        when(accounts.getMyState("cohort-1")).thenReturn(state());
        mvc.perform(student(get(BASE + "/me")).header("X-Organization-Id", TestOrganizations.OTHER))
                .andExpect(status().isOk());
    }

    @Test
    void aServiceComparesTheQueryWithTheHeaderAndEachWayIsCounted() throws Exception {
        when(accounts.getRankingSummary(any(), any())).thenReturn(null);
        double absent = count(OrganizationAssertionMetrics.Result.ABSENT);
        double present = count(OrganizationAssertionMetrics.Result.PRESENT);
        double invalid = count(OrganizationAssertionMetrics.Result.INVALID);
        double mismatch = count(OrganizationAssertionMetrics.Result.MISMATCH);

        mvc.perform(service(get(BASE))).andExpect(status().isOk());
        mvc.perform(service(get(BASE).param("organization_id", TestOrganizations.OTHER)))
                .andExpect(status().isOk());
        mvc.perform(service(get(BASE).param("organization_id", "not-a-uuid")))
                .andExpect(status().isBadRequest());
        mvc.perform(service(get(BASE).param("organization_id", TestOrganizations.TEST_ORGANIZATION_ID)))
                .andExpect(status().isForbidden());

        assertEquals(absent + 1, count(OrganizationAssertionMetrics.Result.ABSENT));
        assertEquals(present + 1, count(OrganizationAssertionMetrics.Result.PRESENT));
        assertEquals(invalid + 1, count(OrganizationAssertionMetrics.Result.INVALID));
        assertEquals(mismatch + 1, count(OrganizationAssertionMetrics.Result.MISMATCH));
    }

    @Test
    void aQueryOfAnotherOrganizationIsA403WithTheAbsoluteMismatchType() throws Exception {
        String body = mvc.perform(service(get(BASE).param("organization_id", TestOrganizations.TEST_ORGANIZATION_ID)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andReturn().getResponse().getContentAsString();

        JsonNode error = objectMapper.readTree(body);
        assertEquals("https://tpi.utn.frc/errors/organization-mismatch", error.path("type").asText());
        assertEquals("FORBIDDEN", error.path("code").asText());
        verifyNoInteractions(accounts);
    }

    @Test
    void aServiceWithoutTheHeaderIs403OrganizationRequiredEvenWithAQuery() throws Exception {
        double required = count(OrganizationAssertionMetrics.Result.REQUIRED);

        String body = mvc.perform(serviceWithoutOrganization(get(BASE)
                        .param("organization_id", TestOrganizations.OTHER)))
                .andExpect(status().isForbidden())
                .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                .andReturn().getResponse().getContentAsString();

        JsonNode error = objectMapper.readTree(body);
        assertEquals("https://tpi.utn.frc/errors/organization-required", error.path("type").asText());
        assertEquals(required + 1, count(OrganizationAssertionMetrics.Result.REQUIRED));
        verifyNoInteractions(accounts);
    }

    @Test
    void aServiceWithAMalformedHeaderIsCountedAsInvalidAndSaysSo() throws Exception {
        double required = count(OrganizationAssertionMetrics.Result.REQUIRED);
        double invalid = count(OrganizationAssertionMetrics.Result.INVALID);

        String body = mvc.perform(serviceWithoutOrganization(get(BASE)).header("X-Organization-Id", "tup"))
                .andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();

        JsonNode error = objectMapper.readTree(body);
        assertEquals("https://tpi.utn.frc/errors/organization-required", error.path("type").asText());
        assertTrue(error.path("message").asText().contains("not a valid UUID"), error.path("message").asText());
        assertEquals(invalid + 1, count(OrganizationAssertionMetrics.Result.INVALID));
        assertEquals(required, count(OrganizationAssertionMetrics.Result.REQUIRED));
        verifyNoInteractions(accounts);
    }

    private JsonNode notFoundBody(MockHttpServletRequestBuilder request) throws Exception {
        String body = mvc.perform(request).andExpect(status().isNotFound())
                .andReturn().getResponse().getContentAsString();
        return objectMapper.readTree(body);
    }

    private double count(OrganizationAssertionMetrics.Result result) {
        return registry.counter(OrganizationAssertionMetrics.ORGANIZATION_ASSERTION,
                "result", result.name().toLowerCase(java.util.Locale.ROOT)).count();
    }

    private static MockHttpServletRequestBuilder student(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "user").header("X-User-Id", STUDENT)
                .header("X-User-Roles", "STUDENT").header("X-Request-Id", REQUEST_ID);
    }

    // The Gateway writes the header from the signed org_id claim of the service token.
    private static MockHttpServletRequestBuilder service(MockHttpServletRequestBuilder request) {
        return serviceWithoutOrganization(request).header("X-Organization-Id", TestOrganizations.OTHER);
    }

    private static MockHttpServletRequestBuilder serviceWithoutOrganization(MockHttpServletRequestBuilder request) {
        return request.header("X-Principal-Type", "service").header("X-Service-Id", "roadmap-service")
                .header("X-Service-Scopes", "MS,accounting.account.read");
    }

    private static AccountStateResponse state() {
        return new AccountStateResponse(new BigDecimal("1.00"), new BigDecimal("1.00"), BigDecimal.ZERO,
                3, 3, 0, 0, true);
    }
}
