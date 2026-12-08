package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coins.ChestRewardResponse;
import ar.edu.utn.frc.tup.p4.dtos.ApiErrorCode;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestAttemptConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ChestRewardRejectedException;
import ar.edu.utn.frc.tup.p4.services.coins.ChestRewardService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP contract of the chest reward; the credit itself is in its MySQL test. */
@SpringBootTest(properties = "app.coins.writer.enabled=true")
@AutoConfigureMockMvc
class ChestRewardControllerTest {

    private static final String PATH = "/api/accounting/courses/course-1/chest-rewards";
    private static final String ATTEMPT = "11111111-1111-4111-8111-111111111111";
    private static final String BODY = """
            {"student_id": "stu-1", "attempt_id": "%s", "amount": 2}""".formatted(ATTEMPT);

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ChestRewardService chestRewards;

    private void answers(ChestRewardResponse.Status answer) {
        when(chestRewards.credit("stu-1", "course-1", UUID.fromString(ATTEMPT), new BigDecimal("2"),
                "roadmap-service")).thenReturn(new ChestRewardResponse(answer, "entry-1", ATTEMPT, "stu-1",
                "course-1", new BigDecimal("2.00"), new BigDecimal("7.00"), Instant.EPOCH));
    }

    @Test
    void aNewCreditIs201InSnakeCase() throws Exception {
        answers(ChestRewardResponse.Status.APPLIED);

        mvc.perform(asService(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("APPLIED"))
                .andExpect(jsonPath("$.ledger_entry_id").value("entry-1"))
                .andExpect(jsonPath("$.balance_after").value(7.00))
                .andExpect(jsonPath("$.ledgerEntryId").doesNotExist());
    }

    @Test
    void aRetryIs200() throws Exception {
        answers(ChestRewardResponse.Status.ALREADY_APPLIED);

        mvc.perform(asService(BODY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("ALREADY_APPLIED"));
    }

    @Test
    void aConflictIs409WithItsCode() throws Exception {
        when(chestRewards.credit(any(), any(), any(), any(), any())).thenThrow(new ChestAttemptConflictException());

        mvc.perform(asService(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_CHEST_ATTEMPT_CONFLICT"));
    }

    @Test
    void aRewardAboveTheLimitIs400SoRoadmapTakesItAsFinal() throws Exception {
        when(chestRewards.credit(any(), any(), any(), any(), any())).thenThrow(new ChestRewardRejectedException(
                ApiErrorCode.CHEST_REWARD_AMOUNT_TOO_LARGE, "The reward is above the limit of one chest reward"));

        mvc.perform(asService(BODY))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_CHEST_REWARD_AMOUNT_TOO_LARGE"));
    }

    @Test
    void aBalanceOverflowIs422InsteadOfA500() throws Exception {
        when(chestRewards.credit(any(), any(), any(), any(), any())).thenThrow(new ChestRewardRejectedException(
                ApiErrorCode.CHEST_REWARD_BALANCE_OVERFLOW, "The balance would pass the maximum allowed"));

        mvc.perform(asService(BODY))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_CHEST_REWARD_BALANCE_OVERFLOW"));
    }

    @Test
    void invalidAmountsAndIdsNeverReachTheService() throws Exception {
        for (String amount : new String[] {"0", "-2", "2.001", "null", "12345678901"}) {
            mvc.perform(asService("""
                    {"student_id": "stu-1", "attempt_id": "%s", "amount": %s}""".formatted(ATTEMPT, amount)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(asService("""
                {"student_id": "stu-1", "attempt_id": "not-a-uuid", "amount": 2}"""))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(chestRewards);
    }

    @Test
    void theOrganizationIsRequired() throws Exception {
        mvc.perform(service(post(PATH), "MS," + ServiceScopes.REWARD_WRITE)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ORGANIZATION_REQUIRED"));
        verifyNoInteractions(chestRewards);
    }

    @Test
    void aServiceWithoutTheScopeIs403() throws Exception {
        mvc.perform(service(withOrganization(), "MS," + ServiceScopes.ACCOUNT_READ)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isForbidden());
        verifyNoInteractions(chestRewards);
    }

    private static MockHttpServletRequestBuilder asService(String body) {
        return service(withOrganization(), "MS," + ServiceScopes.REWARD_WRITE)
                .contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private static MockHttpServletRequestBuilder withOrganization() {
        return post(PATH).header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private static MockHttpServletRequestBuilder service(MockHttpServletRequestBuilder request, String scopes) {
        return request.header("X-Principal-Type", "service").header("X-Service-Id", "roadmap-service")
                .header("X-Service-Scopes", scopes);
    }
}
