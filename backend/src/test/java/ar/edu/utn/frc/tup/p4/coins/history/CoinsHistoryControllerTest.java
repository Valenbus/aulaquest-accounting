package ar.edu.utn.frc.tup.p4.coins.history;

import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Endpoint authorization, role rules and query marshaling of the history API. */
@SpringBootTest(classes = ar.edu.utn.frc.tup.p4.Application.class,
        properties = "app.coins.history.enabled=true")
@AutoConfigureMockMvc
@Import(CoinsHistoryControllerTest.MockHistoryTestConfiguration.class)
class CoinsHistoryControllerTest {

    private static final String HISTORY_ROUTE = "/api/accounting/courses/{courseId}/accounts/me/coins-movements";
    private static final String ADMIN_ROUTE =
            "/api/accounting/courses/{courseId}/accounts/{studentId}/coins-movements";
    private static final String USER = "00000000-0000-4000-8000-0000000000a1";

    @Autowired
    private MockMvc mockMvc;
    @Autowired
    private CoinsHistoryService coinsHistoryService;

    @BeforeEach
    void resetMocks() {
        reset(coinsHistoryService);
    }

    @Test
    void rejectsRequestWithoutGatewayIdentity() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void studentReadsOwnHistoryWithDefaults() throws Exception {
        ArgumentCaptor<LedgerHistoryQuery> captor = ArgumentCaptor.forClass(LedgerHistoryQuery.class);
        when(coinsHistoryService.currentStudentHistory(anyString(), any(LedgerHistoryQuery.class)))
                .thenReturn(samplePage(1L));

        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").doesNotExist())
                .andExpect(jsonPath("$.total_elements").value(1))
                .andExpect(jsonPath("$.total_pages").value(1))
                .andExpect(jsonPath("$.content[0].movement_type").value("CHALLENGE_CREDIT"));

        verify(coinsHistoryService).currentStudentHistory(eq("course-42"), captor.capture());
        assertEquals(0, captor.getValue().page());
        assertEquals(20, captor.getValue().size());
        assertNull(captor.getValue().from());
        assertNull(captor.getValue().to());
    }

    @Test
    void studentReadsOwnHistoryWithCustomPagingAndWindow() throws Exception {
        ArgumentCaptor<LedgerHistoryQuery> captor = ArgumentCaptor.forClass(LedgerHistoryQuery.class);
        when(coinsHistoryService.currentStudentHistory(anyString(), any(LedgerHistoryQuery.class)))
                .thenReturn(LedgerHistoryPage.empty(new LedgerHistoryQuery(1, 30, null, null)));

        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .param("page", "1").param("size", "30")
                        .param("from", "2026-09-01T00:00:00Z")
                        .param("to", "2026-09-30T00:00:00Z")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isOk());

        verify(coinsHistoryService).currentStudentHistory(eq("course-42"), captor.capture());
        assertEquals(1, captor.getValue().page());
        assertEquals(30, captor.getValue().size());
        assertEquals(Instant.parse("2026-09-01T00:00:00Z"), captor.getValue().from());
        assertEquals(Instant.parse("2026-09-30T00:00:00Z"), captor.getValue().to());
    }

    @Test
    void studentCannotCallAdminRoute() throws Exception {
        mockMvc.perform(get(ADMIN_ROUTE, "course-42", USER)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isForbidden());
    }

    @Test
    void professorIsDeniedBothRoutes() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isForbidden());
        mockMvc.perform(get(ADMIN_ROUTE, "course-42", USER)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isForbidden());
    }

    @Test
    void adminReadsExplicitStudentHistory() throws Exception {
        ArgumentCaptor<LedgerHistoryQuery> captor = ArgumentCaptor.forClass(LedgerHistoryQuery.class);
        when(coinsHistoryService.adminHistory(anyString(), anyString(), any(LedgerHistoryQuery.class)))
                .thenReturn(samplePage(2L));

        mockMvc.perform(get(ADMIN_ROUTE, "course-42", USER)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000ad")
                        .header("X-User-Roles", "ADMIN"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content.length()").value(1))
                .andExpect(jsonPath("$.total_elements").value(2));

        verify(coinsHistoryService).adminHistory(eq(USER), eq("course-42"), captor.capture());
        assertEquals(0, captor.getValue().page());
    }

    @Test
    void adminRouteRequiresAdminRole() throws Exception {
        mockMvc.perform(get(ADMIN_ROUTE, "course-42", USER)
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", "00000000-0000-4000-8000-0000000000d1")
                        .header("X-User-Roles", "PROFESOR"))
                .andExpect(status().isForbidden());
    }

    @Test
    void unknownRolesGrantNothing() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "HACKER"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void missingUserIdIsNeverAuthenticated() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void serviceIdentityIsNotGrantedStudentRoutes() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "accounting-service").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void rejectsNegativePageAndOversizedPage() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .param("page", "-1")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .param("size", "101")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[0].params.min").value(1))
                .andExpect(jsonPath("$.errors[0].params.max").value(100));
    }

    @Test
    void rejectsMalformedDateAndInvertedWindow() throws Exception {
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .param("from", "not-a-date")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(get(HISTORY_ROUTE, "course-42")
                        .param("from", "2026-09-30T00:00:00Z")
                        .param("to", "2026-09-01T00:00:00Z")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors[0].field").value("from"))
                .andExpect(jsonPath("$.errors[0].code").value("ACCOUNTING_TIME_WINDOW_INVALID"));
    }

    @Test
    void anUnknownRouteIsNotFoundInsteadOfBadRequest() throws Exception {
        mockMvc.perform(get("/api/accounting/courses/{courseId}/accounts/me/no-such-resource", "course-42")
                        .header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .header("X-User-Id", USER)
                        .header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    private LedgerHistoryPage samplePage(long total) {
        LedgerEntryView row = new LedgerEntryView(UUID.randomUUID(), new BigDecimal("15.00"),
                new BigDecimal("15.00"), CoinMovementType.CHALLENGE_CREDIT, "ch-7", "challenge credit",
                Instant.parse("2026-09-05T12:00:00Z"), null, null);
        return LedgerHistoryPage.of(List.of(row), new LedgerHistoryQuery(0, 20, null, null), total);
    }

    @Configuration
    static class MockHistoryTestConfiguration {
        /**
         * Primary so it wins over the real {@code CoinsHistoryServiceImpl}, which
         * also activates once {@code app.coins.history.enabled=true} is set (needed
         * only so {@code CoinsHistoryController} itself turns on) and stays inert.
         * @return the mock this test class configures per scenario
         */
        @Bean
        @Primary
        public CoinsHistoryService coinsHistoryService() {
            return mock(CoinsHistoryService.class);
        }
    }
}