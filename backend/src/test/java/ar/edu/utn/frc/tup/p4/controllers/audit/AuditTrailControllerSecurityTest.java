package ar.edu.utn.frc.tup.p4.controllers.audit;

import ar.edu.utn.frc.tup.p4.configs.TraceCorrelationFilter;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The audit trail behind the real filters (request id, gateway identity and
 * security chain): only an ADMIN reaches the use case, and every other caller
 * gets the full ErrorApi as application/problem+json, with its request id.
 * The matrix only checks the status and the error; this checks the body.
 */
@SpringBootTest(properties = "app.audit.query.enabled=true")
class AuditTrailControllerSecurityTest {
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000a1";
    private static final String TRAIL = "/api/accounting/courses/course-1/accounts/" + STUDENT + "/audit-trail";
    private static final String REQUEST_ID = "req-audit-1";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private TraceCorrelationFilter requestIdFilter;
    @MockitoBean
    private AuditTrailService auditTrail;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(requestIdFilter, context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aStudentGetsTheFull403BodyAndNeverReachesTheTrail() throws Exception {
        mvc.perform(asUser("ALUMNO").header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isForbidden())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.title").value("Forbidden"))
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.detail").value("Access denied"))
                .andExpect(jsonPath("$.instance").value(TRAIL))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.params").isMap())
                .andExpect(jsonPath("$.errors").isArray())
                .andExpect(jsonPath("$.timestamp").exists())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.path").value(TRAIL))
                .andExpect(jsonPath("$.request_id").value(REQUEST_ID))
                .andExpect(jsonPath("$.validation_errors").isMap());
        verifyNoInteractions(auditTrail);
    }

    @Test
    void anAdminWithAnInvalidPageSizeGetsAValidationError() throws Exception {
        mvc.perform(asUser("ADMIN").param("size", "abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
        verifyNoInteractions(auditTrail);
    }

    @Test
    void everyRoleButAdminIsForbidden() throws Exception {
        for (String role : List.of("ALUMNO", "PROFESOR", "GESTOR")) {
            mvc.perform(asUser(role))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        }
        mvc.perform(get(TRAIL).header("X-Principal-Type", "service").header("X-Service-Id", "tpi-market").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-Service-Scopes", "MS accounting.account.read"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        verifyNoInteractions(auditTrail);
    }

    @Test
    void aCallerWithoutIdentityGetsTheFull401Body() throws Exception {
        mvc.perform(get(TRAIL).header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.error").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.instance").value(TRAIL))
                .andExpect(jsonPath("$.request_id").value(REQUEST_ID));
        verifyNoInteractions(auditTrail);
    }

    @Test
    void anAdminReachesTheTrail() throws Exception {
        when(auditTrail.adminTrail(eq(STUDENT), eq("course-1"), any()))
                .thenReturn(new AuditTrailPage(List.of(), 0, 20, 0L, 0));

        mvc.perform(asUser("ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(0));
        verify(auditTrail).adminTrail(eq(STUDENT), eq("course-1"), any());
    }

    private static MockHttpServletRequestBuilder asUser(String roles) {
        return get(TRAIL).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-User-Id", "00000000-0000-4000-8000-0000000000c1")
                .header("X-User-Roles", roles);
    }
}
