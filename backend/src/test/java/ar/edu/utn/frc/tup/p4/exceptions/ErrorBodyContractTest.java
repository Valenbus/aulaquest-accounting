package ar.edu.utn.frc.tup.p4.exceptions;

import ar.edu.utn.frc.tup.p4.configs.TraceCorrelationFilter;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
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

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The body of an HTTP error, with the real filters and handlers: the same
 * ErrorApi for 401, 403, 404 and 500, in snake_case, with the request id that
 * finds the case in the logs and without internal detail. Same context as
 * InventoryQueryControllerErrorsTest, so it is not started twice.
 */
@SpringBootTest(properties = "app.inventory.queries.enabled=true")
class ErrorBodyContractTest {
    private static final String ITEMS = "/api/accounting/courses/course-1/accounts/00000000-0000-4000-8000-0000000000a1/items";
    private static final String REQUEST_ID = "req-7f3a";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private TraceCorrelationFilter requestIdFilter;
    @MockitoBean
    private InventoryQueryService inventory;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(requestIdFilter, context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aRequestWithoutIdentityIs401WithTheSharedBody() throws Exception {
        mvc.perform(get(ITEMS).header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.status").value(401))
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.message").value("Authentication is required"))
                .andExpect(jsonPath("$.path").value(ITEMS))
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.request_id").value(REQUEST_ID));
    }

    @Test
    void aRoleDeniedIs403WithTheSameBodyAndItsRequestId() throws Exception {
        mvc.perform(asUser("PROFESOR", ITEMS).header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.path").value(ITEMS))
                .andExpect(jsonPath("$.request_id").value(REQUEST_ID));
    }

    @Test
    void anUnexpectedFailureIs500WithAFixedMessageAndNoInternalDetail() throws Exception {
        when(inventory.getInventory(any(), any(), any()))
                .thenThrow(new IllegalStateException("jdbc:mysql://accounting-db:3306 refused the connection"));

        mvc.perform(asUser("ADMIN", ITEMS).header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"))
                .andExpect(jsonPath("$.message").value("Accounting could not complete the request."))
                .andExpect(jsonPath("$.message", not(containsString("jdbc"))))
                .andExpect(jsonPath("$.request_id").value(REQUEST_ID));
    }

    @Test
    void aRequestTheGatewaySentWithoutIdStillGetsOneInTheBody() throws Exception {
        mvc.perform(get(ITEMS))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.request_id").isNotEmpty());
    }

    @Test
    void anUnknownRouteIs404WithoutEchoingWhatSpringLookedFor() throws Exception {
        String unknown = "/api/accounting/does-not-exist";

        mvc.perform(asUser("ADMIN", unknown))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("RESOURCE_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("Resource not found"));
    }

    @Test
    void multiWordFieldsTravelInSnakeCaseOnly() throws Exception {
        mvc.perform(asUser("ADMIN", ITEMS + "-history").param("size", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validation_errors.size").value("Invalid value"))
                .andExpect(jsonPath("$.request_id").exists())
                .andExpect(jsonPath("$.validationErrors").doesNotExist())
                .andExpect(jsonPath("$.requestId").doesNotExist());
    }

    private static MockHttpServletRequestBuilder asUser(String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", "00000000-0000-4000-8000-0000000000c1")
                .header("X-User-Roles", roles);
    }
}
