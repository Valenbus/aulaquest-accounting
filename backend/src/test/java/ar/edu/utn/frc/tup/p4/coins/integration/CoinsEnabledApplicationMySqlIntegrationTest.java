package ar.edu.utn.frc.tup.p4.coins.integration;

import ar.edu.utn.frc.tup.p4.dtos.coins.AccountReconciliationResult;
import ar.edu.utn.frc.tup.p4.services.coins.BalanceReconciliationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsCreditService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * G5: the whole application with every coins flag on (the reversal handler is
 * off in application.properties, so it is turned on here), over the real
 * adapters and MySQL. A credit is written, then read back
 * through the gateway-authenticated history routes and reconciled.
 */
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "app.coins.writer.enabled=true",
        "app.coins.history.enabled=true",
        "app.coins.reconciliation.enabled=true",
        "app.coins.reversal-handler.enabled=true"
})
class CoinsEnabledApplicationMySqlIntegrationTest extends AbstractCoinsMySqlIntegrationTest {

    private static final String ME_ROUTE = "/api/accounting/courses/{courseId}/accounts/me/coins-movements";
    private static final String ADMIN_ROUTE =
            "/api/accounting/courses/{courseId}/accounts/{studentId}/coins-movements";

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private CoinsCreditService creditService;

    @Autowired
    private BalanceReconciliationService reconciliationService;

    private UUID creditedAccount(String student, String cohort) {
        UUID accountId = createAccount(student, cohort);
        transactionTemplate.executeWithoutResult(status -> creditService.applyChallengeCredit(
                UUID.randomUUID().toString(), accountId, UUID.randomUUID().toString(), new BigDecimal("40.00")));
        return accountId;
    }

    @Test
    @DisplayName("a student reads their own credit through the gateway headers")
    void studentReadsOwnHistory() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        creditedAccount(student, cohort);

        mockMvc.perform(get(ME_ROUTE, cohort)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", student)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.content[0].movement_type").value("CHALLENGE_CREDIT"))
                .andExpect(jsonPath("$.content[0].balance_after").value(40.0));
    }

    @Test
    @DisplayName("an ADMIN reads a student's history and a PROFESOR is refused")
    void adminReadsAndProfessorIsRefused() throws Exception {
        String student = UUID.randomUUID().toString();
        String cohort = UUID.randomUUID().toString();
        creditedAccount(student, cohort);

        mockMvc.perform(get(ADMIN_ROUTE, cohort, student)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(1));
        mockMvc.perform(get(ADMIN_ROUTE, cohort, student)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", UUID.randomUUID().toString())
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("a request without gateway identity is rejected")
    void missingIdentityIsUnauthorized() throws Exception {
        mockMvc.perform(get(ME_ROUTE, UUID.randomUUID().toString()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    @DisplayName("reconciliation over the real account finds balance and ledger consistent")
    void reconciliationIsConsistent() {
        UUID accountId = creditedAccount(UUID.randomUUID().toString(), UUID.randomUUID().toString());

        AccountReconciliationResult result = reconciliationService.reconcileAccount(accountId);

        assertTrue(result.isConsistent());
    }
}
