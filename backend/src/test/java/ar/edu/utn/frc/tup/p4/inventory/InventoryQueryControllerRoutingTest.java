package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.controllers.accounts.AccountController;
import ar.edu.utn.frc.tup.p4.controllers.inventory.InventoryQueryController;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountStateResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.util.List;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Route mapping of the inventory controller alone, without the security chain. */
class InventoryQueryControllerRoutingTest {

    private final InventoryQueryService inventory = mock(InventoryQueryService.class);
    private final AccountQueryService accounts = mock(AccountQueryService.class);

    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.standaloneSetup(new InventoryQueryController(inventory), new AccountController(accounts))
                .addPlaceholderValue("app.api.private-path", "/api/accounting")
                .build();
    }

    @Test
    void theBasePathComesFromTheConfiguredPropertyNotFromTheCode() throws Exception {
        MockMvc custom = MockMvcBuilders.standaloneSetup(new InventoryQueryController(inventory))
                .addPlaceholderValue("app.api.private-path", "/private/accounting")
                .build();
        when(inventory.getMyInventory("c1", null)).thenReturn(new InventoryResponse(List.of()));

        custom.perform(get("/private/accounting/courses/c1/accounts/me/items")).andExpect(status().isOk());
        custom.perform(get("/api/accounting/courses/c1/accounts/me/items")).andExpect(status().isNotFound());
    }

    @Test
    void meIsTheOwnRouteAndNotAStudentCalledMe() throws Exception {
        when(inventory.getMyInventory("c1", null)).thenReturn(new InventoryResponse(List.of()));

        mvc.perform(get("/api/accounting/courses/c1/accounts/me/items")).andExpect(status().isOk());

        verify(inventory).getMyInventory("c1", null);
        verify(inventory, never()).getInventory("me", "c1", null);
    }

    @Test
    void theStatusFilterReachesTheUseCaseRepeatedOrCommaSeparated() throws Exception {
        List<String> wanted = List.of("AVAILABLE", "EQUIPPED");
        when(inventory.getMyInventory("c1", wanted)).thenReturn(new InventoryResponse(List.of()));
        when(inventory.getInventory("s1", "c1", wanted)).thenReturn(new InventoryResponse(List.of()));

        mvc.perform(get("/api/accounting/courses/c1/accounts/me/items?status=AVAILABLE&status=EQUIPPED"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/accounting/courses/c1/accounts/s1/items?status=AVAILABLE,EQUIPPED"))
                .andExpect(status().isOk());

        verify(inventory).getMyInventory("c1", wanted);
        verify(inventory).getInventory("s1", "c1", wanted);
    }

    @Test
    void theInventoryRoutesDoNotCollideWithTheAccountRoutes() throws Exception {
        when(accounts.getMyState("c1")).thenReturn(new AccountStateResponse(BigDecimal.ZERO, BigDecimal.ZERO,
                BigDecimal.ZERO, 0, 3, 0, 0, true));
        when(inventory.getMyInventory("c1", null)).thenReturn(new InventoryResponse(List.of()));
        when(inventory.getEquipSummary("s1", "c1"))
                .thenReturn(new EquipSummaryResponse(0, 0, BigDecimal.ZERO, List.of()));

        mvc.perform(get("/api/accounting/courses/c1/accounts/me")).andExpect(status().isOk());
        mvc.perform(get("/api/accounting/courses/c1/accounts/me/items")).andExpect(status().isOk());
        mvc.perform(get("/api/accounting/courses/c1/accounts/s1/equip-summary")).andExpect(status().isOk());

        verify(accounts).getMyState("c1");
        verify(inventory).getMyInventory("c1", null);
        verify(inventory).getEquipSummary("s1", "c1");
    }

    @Test
    void onlyTheFourDocumentedRoutesExist() throws Exception {
        mvc.perform(get("/api/accounting/courses/c1/accounts/s1/items/extra")).andExpect(status().isNotFound());
        mvc.perform(get("/api/accounting/courses/c1/inventory")).andExpect(status().isNotFound());
        mvc.perform(post("/api/accounting/courses/c1/accounts/me/items")).andExpect(status().isMethodNotAllowed());
    }
}
