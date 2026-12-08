package ar.edu.utn.frc.tup.p4.permissions;

import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * B4 of the 2026-11-04 audit. Until P1 is answered one inventory permission
 * covers the own and another student's inventory, so the /{studentId} routes
 * require an ADMIN in the use case, as coins, lives and holds do: with
 * authz.mode=on a student granted accounting.inventory.read still cannot read
 * another student's items. The real inventory services run, not doubles.
 */
@SpringBootTest(properties = {"app.inventory.queries.enabled=true",
        "app.inventory.writer.enabled=true", "authz.mode=on"})
@Import(InventoryStaffRoutesRequireAdminMvcTest.Permissions.class)
class InventoryStaffRoutesRequireAdminMvcTest {
    private static final String ACCOUNTS = "/api/accounting/courses/cohort-1/accounts/";
    private static final String OTHER_STUDENT = "00000000-0000-4000-8000-0000000000b2";
    private static final String PERSON = "00000000-0000-4000-8000-0000000000a1";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private PermissionSourceStub permissions;
    @Autowired
    private PermissionCache cache;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        permissions.clear();
        cache.invalidateAll();
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.INVENTORY_READ,
                AccountingPermissions.INVENTORY_SUMMARY_READ);
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"items", "items-history", "items-movements", "equip-summary"})
    void aStudentWithTheInventoryPermissionCannotReadAnotherStudent(String route) throws Exception {
        mvc.perform(person("STUDENT", ACCOUNTS + OTHER_STUDENT + "/" + route))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"items", "items-history", "items-movements", "equip-summary"})
    void anAdminWithThePermissionPassesTheCheck(String route) throws Exception {
        // No account is stored: past the check, the lookup answers 404.
        mvc.perform(person("ADMIN", ACCOUNTS + OTHER_STUDENT + "/" + route))
                .andExpect(status().isNotFound());
    }

    private static MockHttpServletRequestBuilder person(String role, String route) {
        return get(route).header("X-Principal-Type", "user").header("X-User-Id", PERSON)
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
