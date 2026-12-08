package ar.edu.utn.frc.tup.p4.controllers.audit;

import ar.edu.utn.frc.tup.p4.support.AbstractDomainMySqlIntegrationTest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.micrometer.tracing.test.autoconfigure.AutoConfigureTracing;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The correlation that docs/observability/audit.md promises, end to end with
 * every filter of the application, the real tracer and real MySQL: the
 * traceparent and the X-Request-Id of the Gateway are the trace_id and the
 * request_id stored in audit_entries, and the audit trail gives them back, so
 * an audited action leads to the logs of its request.
 */
@AutoConfigureMockMvc
@AutoConfigureTracing
@TestPropertySource(properties = "app.audit.query.enabled=true")
class AuditTrailCorrelationMySqlIntegrationTest extends AbstractDomainMySqlIntegrationTest {
    private static final String TRACE_ID = "4bf92f3577b34da6a3ce929d0e0e4736";
    private static final String TRACEPARENT = "00-" + TRACE_ID + "-00f067aa0ba902b7-01";
    private static final String REQUEST_ID = "req-audit-correlation";
    private static final String ADMIN = "7c9e6679-7425-40de-944b-e07fc1f90ae7";

    @Autowired
    private MockMvc mvc;

    private final String student = UUID.randomUUID().toString();
    private final String cohort = UUID.randomUUID().toString();
    private UUID account;

    @BeforeEach
    void openAccount() {
        account = createAccount(student, cohort);
    }

    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM audit_entries_audit WHERE account_id = ?", account.toString());
        jdbcTemplate.update("DELETE FROM audit_entries WHERE account_id = ?", account.toString());
    }

    @Test
    void theTraceAndRequestOfTheGatewayAreStoredAndGivenBack() throws Exception {
        mvc.perform(asAdmin().header("traceparent", TRACEPARENT).header("X-Request-Id", REQUEST_ID))
                .andExpect(status().isOk());

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT action, trace_id, request_id FROM audit_entries "
                + "WHERE account_id = ?", account.toString());
        assertThat(row).containsEntry("action", "AUDIT_TRAIL_QUERY")
                .containsEntry("trace_id", TRACE_ID)
                .containsEntry("request_id", REQUEST_ID);

        // The row of the first query is written after its commit: the next query reads it.
        mvc.perform(asAdmin())
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].action").value("AUDIT_TRAIL_QUERY"))
                .andExpect(jsonPath("$.content[0].trace_id").value(TRACE_ID))
                .andExpect(jsonPath("$.content[0].request_id").value(REQUEST_ID));
    }

    @Test
    void aRequestWithoutTraceStillGetsATraceAndARequestIdToFindItsLogs() throws Exception {
        mvc.perform(asAdmin()).andExpect(status().isOk());

        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT trace_id, request_id FROM audit_entries "
                + "WHERE account_id = ?", account.toString());
        assertThat((String) row.get("trace_id")).matches("[0-9a-f]{32}");
        assertThat((String) row.get("request_id")).isNotBlank();
    }

    @Test
    void theTrailOfAStudentWithoutAccountIsNotFoundAndItsRejectionIsStored() throws Exception {
        String missing = UUID.randomUUID().toString();
        String requestId = "req-missing-" + missing;

        mvc.perform(asAdmin(missing).header("X-Request-Id", requestId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("ACCOUNTING_ACCOUNT_NOT_FOUND"));

        // The exception rolls the read-only transaction back: the line must be written at once.
        Map<String, Object> row = jdbcTemplate.queryForMap("SELECT action, result, reason, account_id FROM "
                + "audit_entries WHERE request_id = ?", requestId);
        jdbcTemplate.update("DELETE FROM audit_entries_audit WHERE request_id = ?", requestId);
        jdbcTemplate.update("DELETE FROM audit_entries WHERE request_id = ?", requestId);
        assertThat(row).containsEntry("action", "AUDIT_TRAIL_QUERY")
                .containsEntry("result", "REJECTED")
                .containsEntry("reason", "ACCOUNT_NOT_FOUND");
        assertThat(row.get("account_id")).isNull();
    }

    private MockHttpServletRequestBuilder asAdmin() {
        return asAdmin(student);
    }

    private MockHttpServletRequestBuilder asAdmin(String studentId) {
        return get("/api/accounting/courses/" + cohort + "/accounts/" + studentId + "/audit-trail")
                .header("X-Principal-Type", "user").header("X-User-Id", ADMIN).header("X-User-Roles", "ADMIN");
    }
}
