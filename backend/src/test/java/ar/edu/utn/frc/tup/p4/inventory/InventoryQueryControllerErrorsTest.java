package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * How the inventory routes answer when the use case fails, with the real security chain and the
 * real error handlers (the inventory one and the global one) of the application.
 */
@SpringBootTest(properties = "app.inventory.queries.enabled=true")
class InventoryQueryControllerErrorsTest {

    private static final String BASE = "/api/accounting/courses/course-1/accounts";

    @Autowired
    private WebApplicationContext context;
    @MockitoBean
    private InventoryQueryService inventory;

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
    }

    @Test
    void aDenialByTheUseCaseIs403WithoutSayingWhatExists() throws Exception {
        when(inventory.getEquipSummary("other", "course-1")).thenThrow(new InventoryAccessDeniedException());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/other/equip-summary"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.status").value(403))
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"))
                .andExpect(jsonPath("$.message").value("Access denied"))
                .andExpect(jsonPath("$.path").value(BASE + "/other/equip-summary"))
                .andExpect(jsonPath("$.timestamp").exists());
    }

    @Test
    void aRoleDeniedByPreAuthorizeHasTheSameCodeAsADenialByTheUseCase() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000b1", "PROFESOR", BASE + "/00000000-0000-4000-8000-0000000000a1/items"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        verifyNoInteractions(inventory);
    }

    @Test
    void anInvalidQueryIs400() throws Exception {
        when(inventory.getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, 500))
                .thenThrow(new InvalidInventoryQueryException("Page size must be between 1 and 100"));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("size", "500"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400))
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.message").value("Page size must be between 1 and 100"));
    }

    @Test
    void aParameterThatIsNotANumberIs400AndTheValueIsNotEchoed() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("size", "<script>"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.validation_errors.size").value("Invalid value"))
                .andExpect(jsonPath("$.message", not(containsString("<script>"))))
                .andExpect(jsonPath("$.validation_errors.size", not(containsString("<script>"))));
        verifyNoInteractions(inventory);
    }

    @Test
    void aMissingAccountIs404ThroughTheGlobalHandler() throws Exception {
        when(inventory.getInventory("ghost", "course-1", null))
                .thenThrow(new AccountNotFoundException("ghost", "course-1"));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/ghost/items"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404))
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"))
                .andExpect(jsonPath("$.path").value(BASE + "/ghost/items"));
    }

    @Test
    void anUnexpectedFailureIs500NeverAnEmptyResult() throws Exception {
        when(inventory.getInventory(any(), any(), any())).thenThrow(new IllegalStateException("database down"));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(jsonPath("$.error").value("INTERNAL_ERROR"));
    }

    @Test
    void aPageThatIsNotANumberIs400NamingThePageAndNeverReachesTheUseCase() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("page", "one"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.validation_errors.page").value("Invalid value"));

        verifyNoInteractions(inventory);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }
}
