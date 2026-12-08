package ar.edu.utn.frc.tup.p4.controllers;

import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantAppliedEntry;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOperation;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantOutcome;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConcept;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantConceptResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantPolicyResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRejection;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantRequest;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkipReason;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantSkippedEntry;
import ar.edu.utn.frc.tup.p4.dtos.coins.CoinGrantTarget;
import ar.edu.utn.frc.tup.p4.exceptions.coins.CoinGrantRejectedException;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantLimits;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantOrganizationService;
import ar.edu.utn.frc.tup.p4.services.coins.CoinGrantService;
import ar.edu.utn.frc.tup.p4.services.coins.CourseBalanceService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** The HTTP contract of coins moved by hand; the writing itself is in its MySQL test. */
@SpringBootTest(properties = {"app.coins.writer.enabled=true", "app.coins.grant.enabled=true",
    "app.coins.grant.allowed-roles=PROFESSOR,ADMIN", "app.coins.grant.allowed-targets=SINGLE"})
@AutoConfigureMockMvc
class CoinGrantControllerTest {

    private static final String PATH = "/api/accounting/courses/course-1/coin-grants";
    private static final UUID GRANT = UUID.fromString("11111111-1111-4111-8111-111111111111");
    private static final String STUDENT = "22222222-2222-4222-8222-222222222222";
    private static final String OTHER = "\"OTHER\"";
    private static final String BODY = """
            {"grant_id": "%s", "amount": 50.50, "concept": "CLASS_WORK", "target": "SINGLE",
             "student_ids": ["%s"]}""".formatted(GRANT, STUDENT);

    @Autowired
    private MockMvc mvc;

    /** Lives in the configuration of the holds, off in this test. */
    @MockitoBean
    private CoinGrantLimits limits;

    @MockitoBean
    private CoinGrantService coinGrants;

    // Its routes are covered by EndpointPermissionMatrixTest; here only the cohort ones run.
    @MockitoBean
    private CoinGrantOrganizationService coinGrantOrganization;

    @MockitoBean
    private CourseBalanceService courseBalances;

    private static CoinGrantResponse response() {
        return new CoinGrantResponse(GRANT, "course-1", CoinGrantOperation.CREDIT, new BigDecimal("50.50"),
                CoinGrantTarget.SELECTED, 1, new BigDecimal("50.50"),
                List.of(new CoinGrantAppliedEntry(STUDENT, UUID.randomUUID(), new BigDecimal("230.50"))), 1,
                List.of(new CoinGrantSkippedEntry("other", CoinGrantSkipReason.ACCOUNT_INACTIVE)), Instant.EPOCH);
    }

    private static MockHttpServletRequestBuilder asPerson(MockHttpServletRequestBuilder request, String role) {
        return request.header("X-Principal-Type", "user")
                .header("X-User-Id", "00000000-0000-4000-8000-0000000000a1")
                .header("X-User-Roles", role)
                .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
    }

    private static MockHttpServletRequestBuilder grant(String body) {
        return asPerson(post(PATH), "PROFESSOR").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void aNewOperationIs201InSnakeCase() throws Exception {
        when(coinGrants.grant(eq("course-1"), any())).thenReturn(new CoinGrantOutcome(response(), false));

        mvc.perform(grant(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.grant_id").value(GRANT.toString()))
                .andExpect(jsonPath("$.applied_count").value(1))
                .andExpect(jsonPath("$.applied[0].total_balance").value(230.50))
                .andExpect(jsonPath("$.skipped[0].reason").value("ACCOUNT_INACTIVE"))
                .andExpect(jsonPath("$.appliedCount").doesNotExist());
    }

    @Test
    void anAbsentOperationIsACredit() throws Exception {
        when(coinGrants.grant(eq("course-1"), any())).thenReturn(new CoinGrantOutcome(response(), false));

        mvc.perform(grant(BODY)).andExpect(status().isCreated());

        ArgumentCaptor<CoinGrantRequest> request = ArgumentCaptor.forClass(CoinGrantRequest.class);
        verify(coinGrants).grant(eq("course-1"), request.capture());
        assertEquals(CoinGrantOperation.CREDIT, request.getValue().operation());
    }

    @Test
    void aRetryIs200() throws Exception {
        when(coinGrants.grant(eq("course-1"), any())).thenReturn(new CoinGrantOutcome(response(), true));

        mvc.perform(grant(BODY)).andExpect(status().isOk());
    }

    @Test
    void eachRejectionAnswersItsCode() throws Exception {
        when(coinGrants.grant(any(), any()))
                .thenThrow(new CoinGrantRejectedException(CoinGrantRejection.COHORT_ARCHIVED))
                .thenThrow(new CoinGrantRejectedException(CoinGrantRejection.DEBIT_DISABLED));

        mvc.perform(grant(BODY))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_COIN_GRANT_COHORT_ARCHIVED"));
        mvc.perform(grant(BODY))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_COIN_GRANT_DEBIT_DISABLED"));
    }

    @Test
    void anInvalidBodyNeverReachesTheService() throws Exception {
        String shape = """
                {"grant_id": "%s", "amount": %s, "concept": %s, "reason": %s, "target": "SINGLE",
                 "student_ids": ["%s"]}""";
        for (String amount : new String[] {"0", "-2", "2.001", "null", "12345678901"}) {
            mvc.perform(grant(shape.formatted(GRANT, amount, OTHER, "\"ok\"", STUDENT)))
                    .andExpect(status().isBadRequest());
        }
        for (String concept : new String[] {"null", "\"UNKNOWN\""}) {
            mvc.perform(grant(shape.formatted(GRANT, "1", concept, "\"ok\"", STUDENT)))
                    .andExpect(status().isBadRequest());
        }
        mvc.perform(grant(shape.formatted(GRANT, "1", OTHER, "\"" + "x".repeat(101) + "\"", STUDENT)))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(coinGrants);
    }

    @Test
    void aListAboveTheBodyLimitNeverReachesTheService() throws Exception {
        String students = java.util.stream.IntStream.rangeClosed(0, CoinGrantRequest.MAX_STUDENT_IDS)
                .mapToObj(i -> "\"" + new UUID(0, i) + "\"")
                .collect(java.util.stream.Collectors.joining(", ", "[", "]"));

        mvc.perform(grant("""
                {"grant_id": "%s", "amount": 1, "concept": "CLASS_WORK", "target": "SELECTED",
                 "student_ids": %s}""".formatted(GRANT, students)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.validation_errors.studentIds").exists());
        verifyNoInteractions(coinGrants);
    }

    @Test
    void aStudentOrAGestorNeverReachesTheService() throws Exception {
        for (String role : new String[] {"ALUMNO", "GESTOR"}) {
            mvc.perform(asPerson(post(PATH), role).contentType(MediaType.APPLICATION_JSON).content(BODY))
                    .andExpect(status().isForbidden());
        }
        verifyNoInteractions(coinGrants);
    }

    @Test
    void thePolicyAnswersInSnakeCase() throws Exception {
        when(coinGrants.policy("course-1")).thenReturn(new CoinGrantPolicyResponse(Set.of(CoinGrantTarget.SINGLE),
                false, BigDecimal.TEN, 5, List.of(CoinGrantConceptResponse.of(CoinGrantConcept.OTHER))));

        mvc.perform(asPerson(get(PATH + "/policy"), "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowed_targets[0]").value("SINGLE"))
                .andExpect(jsonPath("$.debit_enabled").value(false))
                .andExpect(jsonPath("$.max_amount").value(10))
                .andExpect(jsonPath("$.max_students").value(5))
                .andExpect(jsonPath("$.concepts[0].code").value("OTHER"))
                .andExpect(jsonPath("$.concepts[0].label").value("Otro motivo"))
                .andExpect(jsonPath("$.concepts[0].requires_reason").value(true));
    }
}
