package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldConfirmResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldSyncResult;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldSyncService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "app.holds.http.enabled=true")
class CoinHoldCommandControllerSecurityTest {

    private static final String CREATE_URL = "/api/accounting/courses/course-1/coin-holds";
    private static final String CONFIRM_URL = "/api/accounting/holds/00000000-0000-4000-8000-000000000001/confirm";

    private static final String VALID_CREATE_BODY = """
            {
              "request_id": "00000000-0000-4000-8000-0000000000a1",
              "student_id": "student-1",
              "order_id": "00000000-0000-4000-8000-0000000000b2",
              "order_type": "DIRECT_PURCHASE",
              "amount": 100
            }
            """;

    private static final String VALID_CONFIRM_BODY = """
            {
              "request_id": "00000000-0000-4000-8000-0000000000a1"
            }
            """;

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private CoinHoldSyncService syncService;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class))
                .build();
    }

    @Test
    void missingScopeReturns403() throws Exception {
        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREATE_BODY)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.ACCOUNT_READ)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));

        verifyNoInteractions(syncService);
    }

    @Test
    void personPrincipalIsRejectedWith403() throws Exception {
        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREATE_BODY)
                        .header("X-Principal-Type", "user")
                        .header("X-User-Id", "00000000-0000-4000-8000-000000000001")
                        .header("X-User-Roles", "ADMIN")
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));

        verifyNoInteractions(syncService);
    }

    @Test
    void missingOrganizationReturns403() throws Exception {
        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREATE_BODY)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE))
                .andExpect(status().isForbidden());

        verifyNoInteractions(syncService);
    }

    @Test
    void missingRequiredFieldReturns400WithPerFieldErrors() throws Exception {
        String invalidBody = """
                {
                  "student_id": "student-1",
                  "order_type": "DIRECT_PURCHASE"
                }
                """;

        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidBody)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("VALIDATION_ERROR"))
                .andExpect(jsonPath("$.errors").isNotEmpty())
                .andExpect(jsonPath("$.validation_errors").isNotEmpty());

        verifyNoInteractions(syncService);
    }

    @Test
    void validCreateRequestReturns201() throws Exception {
        UUID holdId = UUID.randomUUID();
        when(syncService.createHold(eq("course-1"), any(), eq("market-service")))
                .thenReturn(new CoinHoldSyncResult<>(
                        new CoinHoldCreateResponse(holdId, "00000000-0000-4000-8000-0000000000b2",
                                HoldOrderType.DIRECT_PURCHASE, HoldStatus.PENDING,
                                new BigDecimal("100.00"), Instant.now(), "student-1", "course-1"),
                        false));

        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREATE_BODY)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void replayedCreateRequestReturns200() throws Exception {
        UUID holdId = UUID.randomUUID();
        when(syncService.createHold(eq("course-1"), any(), eq("market-service")))
                .thenReturn(new CoinHoldSyncResult<>(
                        new CoinHoldCreateResponse(holdId, "00000000-0000-4000-8000-0000000000b2",
                                HoldOrderType.DIRECT_PURCHASE, HoldStatus.PENDING,
                                new BigDecimal("100.00"), Instant.now(), "student-1", "course-1"),
                        true));

        mvc.perform(post(CREATE_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CREATE_BODY)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("PENDING"));
    }

    @Test
    void validConfirmRequestReturns200() throws Exception {
        UUID holdId = UUID.fromString("00000000-0000-4000-8000-000000000001");
        when(syncService.confirmHold(eq(holdId), any(), eq("market-service")))
                .thenReturn(new CoinHoldSyncResult<>(
                        new CoinHoldConfirmResponse(holdId, "00000000-0000-4000-8000-0000000000b2",
                                HoldOrderType.DIRECT_PURCHASE, HoldStatus.COMMITTED,
                                new BigDecimal("100.00"), "student-1", "course-1"),
                        false));

        mvc.perform(post(CONFIRM_URL)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(VALID_CONFIRM_BODY)
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hold_id").value(holdId.toString()))
                .andExpect(jsonPath("$.status").value("COMMITTED"));
    }
}
