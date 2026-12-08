package ar.edu.utn.frc.tup.p4.permissions;

import ar.edu.utn.frc.tup.p4.authz.DecisionLogger;
import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import ar.edu.utn.frc.tup.p4.support.LogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.event.Level;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * With authz.mode=shadow the role still decides, exactly as before, and every
 * time the permission would have decided otherwise a line authz.shadow.diff is
 * left to review before switching to on.
 */
@SpringBootTest(properties = {"app.audit.query.enabled=true", "authz.mode=shadow"})
@Import(PermissionShadowModeMvcTest.Permissions.class)
class PermissionShadowModeMvcTest {
    private static final String ROUTE = "/api/accounting/courses/cohort-1/accounts/"
            + "00000000-0000-4000-8000-0000000000b2/audit-trail";
    private static final String PERSON = "00000000-0000-4000-8000-0000000000a1";
    private static final String DIFF = "authz.shadow.diff";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private PermissionSourceStub permissions;
    @Autowired
    private PermissionCache cache;
    @MockitoBean
    private AuditTrailService auditTrail;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        permissions.clear();
        cache.invalidateAll();
        when(auditTrail.adminTrail(any(), any(), any())).thenReturn(new AuditTrailPage(List.of(), 0, 20, 0, 0));
    }

    @Test
    void theRoleDecidesAndADifferenceIsLogged() throws Exception {
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_READ);
        try (LogCapture log = LogCapture.start(DecisionLogger.class, Level.INFO)) {
            mvc.perform(person("ADMIN")).andExpect(status().isOk());
            assertTrue(log.messages().stream().anyMatch(DIFF::equals), log.messages().toString());
        }
    }

    @Test
    void onlyTheDisagreementIsLogged() throws Exception {
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.AUDIT_READ);
        try (LogCapture log = LogCapture.start(DecisionLogger.class, Level.INFO)) {
            mvc.perform(person("ADMIN")).andExpect(status().isOk());
            mvc.perform(person("ALUMNO")).andExpect(status().isForbidden());
            assertEquals(1, log.messages().stream().filter(DIFF::equals).count(), log.messages().toString());
        }
    }

    private static MockHttpServletRequestBuilder person(String role) {
        return get(ROUTE).header("X-Principal-Type", "user").header("X-User-Id", PERSON)
                .header("X-User-Roles", role).header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    /** The test's own source of effective permissions. */
    @TestConfiguration
    static class Permissions {
        @Bean
        PermissionSourceStub permissionSourceStub() {
            return new PermissionSourceStub();
        }
    }
}
