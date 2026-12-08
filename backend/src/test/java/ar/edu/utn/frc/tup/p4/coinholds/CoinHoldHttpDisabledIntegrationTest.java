package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCreateRequest;
import ar.edu.utn.frc.tup.p4.support.AbstractMySqlIntegrationTest;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@TestPropertySource(properties = {
        "app.holds.commands.enabled=true",
        "app.holds.http.enabled=false",
        "app.coins.writer.enabled=true",
        "app.holds.direct-purchase-ttl-seconds=300"
})
class CoinHoldHttpDisabledIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private ObjectMapper mapper;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void endpointsDoNotExistWhenHttpFlagIsDisabled() throws Exception {
        CoinHoldCreateRequest request = new CoinHoldCreateRequest(
                UUID.randomUUID(), "student-1", UUID.randomUUID(), "DIRECT_PURCHASE", new BigDecimal("100"), null, null);

        mvc.perform(post("/api/accounting/courses/{courseId}/coin-holds", "course-1")
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(mapper.writeValueAsString(request)))
                .andExpect(status().isNotFound());

        mvc.perform(post("/api/accounting/holds/{holdId}/confirm", UUID.randomUUID())
                        .header("X-Principal-Type", "service")
                        .header("X-Service-Id", "market-service")
                        .header("X-Service-Scopes", "MS," + ServiceScopes.HOLD_WRITE)
                        .header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"request_id\":\"" + UUID.randomUUID() + "\"}"))
                .andExpect(status().isNotFound());
    }
}
