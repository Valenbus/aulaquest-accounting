package ar.edu.utn.frc.tup.p4.permissions;

import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.audit.AuditTrailPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditTrailService;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import ar.edu.utn.frc.tup.p4.services.lives.LivesHistoryService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * With authz.mode=on the permission Users computes decides, not the role: a
 * permission granted on its own opens the route, one denied closes it, and a
 * snapshot of another organization never allows anything.
 */
@SpringBootTest(properties = {"app.audit.query.enabled=true", "app.accounts.queries-enabled=true",
        "app.coins.history.enabled=true", "app.lives.history.enabled=true",
        "app.holds.queries.enabled=true", "authz.mode=on"})
@Import(PermissionAuthorizationMvcTest.Permissions.class)
class PermissionAuthorizationMvcTest {
    private static final String ROUTE = "/api/accounting/courses/cohort-1/accounts/"
            + "00000000-0000-4000-8000-0000000000b2/audit-trail";
    private static final String PERSON = "00000000-0000-4000-8000-0000000000a1";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private PermissionSourceStub permissions;
    @Autowired
    private PermissionCache cache;
    @Autowired
    private ObjectMapper objectMapper;
    @MockitoBean
    private AuditTrailService auditTrail;
    @MockitoBean
    private AccountQueryService accounts;
    @MockitoBean
    private CoinsHistoryService coinsHistory;
    @MockitoBean
    private CoinHoldQueryService coinHolds;
    @MockitoBean
    private LivesHistoryService livesHistory;
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        permissions.clear();
        cache.invalidateAll();
        when(auditTrail.adminTrail(any(), any(), any())).thenReturn(new AuditTrailPage(List.of(), 0, 20, 0, 0));
        when(accounts.getMyState(any())).thenReturn(new AccountStateResponse(
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                0, 0, 0, 0, true));
        when(accounts.getStateForStaff(any())).thenReturn(new AccountStateResponse(
                java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO, java.math.BigDecimal.ZERO,
                0, 0, 0, 0, true));
        when(coinsHistory.currentStudentHistory(any(), any())).thenReturn(
                LedgerHistoryPage.empty(new LedgerHistoryQuery(0, 20, null, null)));
        when(coinsHistory.adminHistory(any(), any(), any())).thenReturn(
                LedgerHistoryPage.empty(new LedgerHistoryQuery(0, 20, null, null)));
    }

    @Test
    void theAdminPackOpensTheRouteAndTheStudentPackDoesNot() throws Exception {
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.AUDIT_READ,
                AccountingPermissions.ACCOUNTS_READ);
        mvc.perform(person("ADMIN")).andExpect(status().isOk());

        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_READ,
                AccountingPermissions.COINS_READ);
        cache.invalidateAll();
        mvc.perform(person("STUDENT")).andExpect(status().isForbidden());
    }

    @Test
    void aPermissionGrantedOnItsOwnDecidesWhateverTheRole() throws Exception {
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.AUDIT_READ);

        mvc.perform(person("STUDENT")).andExpect(status().isOk());
    }

    @Test
    void anAdminWithoutThePermissionIsForbiddenWithTheUsualBody() throws Exception {
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_READ);

        String body = mvc.perform(person("ADMIN")).andExpect(status().isForbidden())
                .andReturn().getResponse().getContentAsString();
        JsonNode error = objectMapper.readTree(body);
        assertEquals("about:blank", error.path("type").asText(), body);
        assertEquals("ACCESS_FORBIDDEN", error.path("error").asText(), body);
        assertEquals(403, error.path("status").asInt());
    }

    @Test
    void aSnapshotOfAnotherOrganizationNeverAllows() throws Exception {
        permissions.grant(PERSON, TestOrganizations.OTHER, AccountingPermissions.AUDIT_READ);

        mvc.perform(person("ADMIN")).andExpect(status().isForbidden());
    }

    @Test
    void ownAccountAndCoinRoutesRequireTheirStudentCodesSeparatelyFromStaffCodes() throws Exception {
        String ownAccount = "/api/accounting/courses/cohort-1/accounts/me";
        String staffAccount = "/api/accounting/courses/cohort-1/accounts/00000000-0000-4000-8000-0000000000b2";
        String ownCoins = ownAccount + "/coins-movements";
        String staffCoins = staffAccount + "/coins-movements";

        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_READ);
        mvc.perform(person("ADMIN", ownAccount)).andExpect(status().isForbidden());
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_SELF_READ);
        cache.invalidateAll();
        mvc.perform(person("STUDENT", ownAccount)).andExpect(status().isOk());

        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_SELF_READ);
        cache.invalidateAll();
        mvc.perform(person("STUDENT", staffAccount)).andExpect(status().isForbidden());
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.ACCOUNTS_READ);
        cache.invalidateAll();
        mvc.perform(person("PROFESSOR", staffAccount)).andExpect(status().isOk());

        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.COINS_READ);
        cache.invalidateAll();
        mvc.perform(person("ADMIN", ownCoins)).andExpect(status().isForbidden());
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.COINS_SELF_READ);
        cache.invalidateAll();
        mvc.perform(person("STUDENT", ownCoins)).andExpect(status().isOk());

        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.COINS_SELF_READ);
        cache.invalidateAll();
        mvc.perform(person("STUDENT", staffCoins)).andExpect(status().isForbidden());
        permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, AccountingPermissions.COINS_READ);
        cache.invalidateAll();
        mvc.perform(person("ADMIN", staffCoins)).andExpect(status().isOk());
    }

    @Test
    void ownCoinHoldsAndLivesRoutesRequireTheirStudentCodesSeparatelyFromStaffCodes() throws Exception {
        String account = "/api/accounting/courses/cohort-1/accounts/";
        String staff = "00000000-0000-4000-8000-0000000000b2";
        for (String[] pair : new String[][] {
                {"me/coin-holds", AccountingPermissions.COINS_SELF_READ, AccountingPermissions.COINS_READ},
                {"me/lives-movements", AccountingPermissions.LIVES_SELF_READ, AccountingPermissions.LIVES_READ}}) {
            String own = account + pair[0];
            String other = account + staff + "/" + pair[0].substring(3);
            permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, pair[2]);
            cache.invalidateAll();
            mvc.perform(person("STUDENT", own)).andExpect(status().isForbidden());
            permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, pair[1]);
            cache.invalidateAll();
            mvc.perform(person("STUDENT", own)).andExpect(status().isOk());
            mvc.perform(person("STUDENT", other)).andExpect(status().isForbidden());
            permissions.grant(PERSON, TestOrganizations.TEST_ORGANIZATION_ID, pair[2]);
            cache.invalidateAll();
            mvc.perform(person("ADMIN", other)).andExpect(status().isOk());
        }
    }

    private static MockHttpServletRequestBuilder person(String role) {
        return person(role, ROUTE);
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
