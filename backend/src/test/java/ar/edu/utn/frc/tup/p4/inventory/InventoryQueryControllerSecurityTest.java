package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import jakarta.servlet.Filter;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The four inventory routes behind the real security chain of the application: the gateway
 * identity filter turns the headers into an Authentication, and @PreAuthorize decides per role.
 * The use case is mocked; what it does with the caller is covered by its own tests.
 */
@SpringBootTest(properties = "app.inventory.queries.enabled=true")
class InventoryQueryControllerSecurityTest {

    private static final String BASE = "/api/accounting/courses/course-1/accounts";
    private static final String ISO_INSTANT = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";
    private static final UUID ITEM = UUID.fromString("11111111-1111-1111-1111-111111111111");
    private static final Instant CREATED = Instant.parse("2026-09-10T09:00:00Z");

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

    // ---- who reaches which route -----------------------------------------------------------

    @Test
    void anAnonymousCallerIsRejectedOnEveryRoute() throws Exception {
        for (String path : allRoutes()) {
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(inventory);
    }

    @Test
    void headersWithoutAPrincipalTypeAreNotAnIdentity() throws Exception {
        mvc.perform(get(BASE + "/me/items").header("X-User-Id", "00000000-0000-4000-8000-0000000000a1").header("X-User-Roles", "ALUMNO"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(inventory);
    }

    @Test
    void anErrorOfTheInventoryAdviceIsAProblemJson() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN",
                        BASE + "/00000000-0000-4000-8000-0000000000a1/items-history?page=abc"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentType(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("about:blank"))
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.code").value("VALIDATION_ERROR"));
    }

    @Test
    void aStudentReachesOnlyTheirOwnRouteAndTheEquipSummary() throws Exception {
        when(inventory.getMyInventory("course-1", null)).thenReturn(new InventoryResponse(List.of()));
        when(inventory.getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1"))
                .thenReturn(new EquipSummaryResponse(2, 0, BigDecimal.ZERO, List.of()));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items")).andExpect(status().isOk());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary")).andExpect(status().isOk());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/items")).andExpect(status().isForbidden());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history")).andExpect(status().isForbidden());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/other/items")).andExpect(status().isForbidden());

        verify(inventory).getMyInventory("course-1", null);
        verify(inventory).getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1");
    }

    @Test
    void anAdministratorReachesEverythingButTheStudentsOwnRoute() throws Exception {
        when(inventory.getInventory("00000000-0000-4000-8000-0000000000a1", "course-1", null))
                .thenReturn(new InventoryResponse(List.of()));
        when(inventory.getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, 20))
                .thenReturn(emptyPage());
        when(inventory.getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1"))
                .thenReturn(new EquipSummaryResponse(0, 0, BigDecimal.ZERO, List.of()));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items")).andExpect(status().isOk());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history")).andExpect(status().isOk());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary")).andExpect(status().isOk());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/me/items")).andExpect(status().isForbidden());
    }

    @Test
    void aTeacherReachesNoInventoryRoute() throws Exception {
        for (String path : allRoutes()) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000b1", "PROFESOR", path)).andExpect(status().isForbidden());
        }
        verifyNoInteractions(inventory);
    }

    @Test
    void anInternalServiceReachesOnlyTheEquipSummary() throws Exception {
        when(inventory.getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1"))
                .thenReturn(new EquipSummaryResponse(1, 0, BigDecimal.ZERO, List.of()));

        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary")).andExpect(status().isOk());
        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/00000000-0000-4000-8000-0000000000a1/items")).andExpect(status().isForbidden());
        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history")).andExpect(status().isForbidden());
        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/me/items")).andExpect(status().isForbidden());

        verify(inventory).getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1");
    }

    @Test
    void aServiceWithoutTheAccountReadScopeIsForbiddenOnTheEquipSummary() throws Exception {
        String path = BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary";

        mvc.perform(asService("roadmap", path))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));
        mvc.perform(asServiceWithScope("roadmap", ServiceScopes.RESERVATION_WRITE, path))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));

        verifyNoInteractions(inventory);
    }

    @Test
    void aServiceWithTheAccountReadScopeReadsTheEquipSummary() throws Exception {
        when(inventory.getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1"))
                .thenReturn(new EquipSummaryResponse(1, 0, BigDecimal.ZERO, List.of()));

        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary"))
                .andExpect(status().isOk());
    }

    @Test
    void aServiceWithoutTheMsScopeIsNotAnIdentity() throws Exception {
        mvc.perform(get(BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary").header("X-Principal-Type", "service")
                        .header("X-Service-Id", "roadmap").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-Service-Scopes", "items.read"))
                .andExpect(status().isUnauthorized());
        verifyNoInteractions(inventory);
    }

    // ---- what the routes pass to the use case ----------------------------------------------

    @Test
    void ownRouteIgnoresAnyStudentIdTheClientSends() throws Exception {
        when(inventory.getMyInventory("course-1", null)).thenReturn(new InventoryResponse(List.of()));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items").param("studentId", "someone-else"))
                .andExpect(status().isOk());

        verify(inventory).getMyInventory("course-1", null);
        verify(inventory, never()).getInventory(any(), any(), any());
    }

    @Test
    void historyPagesDefaultToTheFirstPageOfTheDefaultSize() throws Exception {
        when(inventory.getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, InventoryQueryService.DEFAULT_PAGE_SIZE))
                .thenReturn(emptyPage());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history")).andExpect(status().isOk());

        verify(inventory).getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, InventoryQueryService.DEFAULT_PAGE_SIZE);
    }

    @Test
    void historyPagesTakeThePageAndSizeFromTheQuery() throws Exception {
        when(inventory.getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 2, 50)).thenReturn(emptyPage());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("page", "2").param("size", "50"))
                .andExpect(status().isOk());

        verify(inventory).getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 2, 50);
    }

    @Test
    void theClientCannotChangeTheHistoryOrder() throws Exception {
        when(inventory.getItemHistory(any(), any(), anyInt(), anyInt())).thenReturn(emptyPage());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("sort", "createdDatetime,asc"))
                .andExpect(status().isOk());

        verify(inventory).getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, InventoryQueryService.DEFAULT_PAGE_SIZE);
    }

    // ---- the JSON the routes return --------------------------------------------------------

    @Test
    void inventoryHasTheFieldsOfTheModelAndDoesNotRevealTheStudent() throws Exception {
        when(inventory.getMyInventory("course-1", null)).thenReturn(new InventoryResponse(List.of(
                new InventoryItemResponse(ITEM, "42", "Escudo", "SHIELD", "ABSORB_FAILURE",
                        ApplicableChallengeScope.PRACTICAL_ONLY, ItemStatus.EQUIPPED, CREATED, 2, 1, null, null,
                        EquipmentRow.PRACTICAL, 3, "azure", true),
                new InventoryItemResponse(UUID.fromString("00000000-0000-4000-8000-0000000000c2"), "43", "Boost",
                        "BOOST_XP", "BOOST_XP", null, ItemStatus.AVAILABLE, CREATED, 3, 3, null, null, null, null, null, true))));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[0].itemInstanceId").doesNotExist())
                .andExpect(jsonPath("$.items[0].item_instance_id").value(ITEM.toString()))
                .andExpect(jsonPath("$.items[0].item_name").value("Escudo"))
                .andExpect(jsonPath("$.items[0].item_type").value("SHIELD"))
                .andExpect(jsonPath("$.items[0].status").value("EQUIPPED"))
                .andExpect(jsonPath("$.items[0].created_datetime").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.items[0].catalog_item_id").value("42"))
                .andExpect(jsonPath("$.items[0].item_effect").value("ABSORB_FAILURE"))
                .andExpect(jsonPath("$.items[0].applicable_challenge_scope").value("PRACTICAL_ONLY"))
                .andExpect(jsonPath("$.items[1].applicable_challenge_scope").value(nullValue()))
                .andExpect(jsonPath("$.items[1].item_effect").value("BOOST_XP"))
                .andExpect(jsonPath("$.items[0].catalogItemId").doesNotExist())
                .andExpect(jsonPath("$.items[0].itemEffect").doesNotExist())
                .andExpect(jsonPath("$.items[0].applicableChallengeScope").doesNotExist())
                .andExpect(jsonPath("$.items[0].max_charges").value(2))
                .andExpect(jsonPath("$.items[0].remaining_uses").value(1))
                .andExpect(jsonPath("$.items[0].equipped_row").value("PRACTICAL"))
                .andExpect(jsonPath("$.items[1].equipped_row").value(nullValue()))
                .andExpect(jsonPath("$.items[0].maxCharges").doesNotExist())
                .andExpect(jsonPath("$.items[0].remainingUses").doesNotExist())
                .andExpect(jsonPath("$.items[0].icon_shape").value(3))
                .andExpect(jsonPath("$.items[0].icon_variant").value("azure"))
                .andExpect(jsonPath("$.items[1].icon_shape").value(nullValue()))
                .andExpect(jsonPath("$.items[1].icon_variant").value(nullValue()))
                .andExpect(jsonPath("$.items[0].iconShape").doesNotExist())
                .andExpect(jsonPath("$.student_id").doesNotExist())
                .andExpect(jsonPath("$.items[0].student_id").doesNotExist());
    }

    @Test
    void anEmptyInventoryIsAnEmptyListNotAnError() throws Exception {
        when(inventory.getMyInventory("course-1", null)).thenReturn(new InventoryResponse(List.of()));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void historyHasThePageEnvelopeAndTheConsumptionFields() throws Exception {
        when(inventory.getItemHistory("00000000-0000-4000-8000-0000000000a1", "course-1", 0, 20)).thenReturn(new ItemHistoryPageResponse(List.of(
                new ItemHistoryEntryResponse(ITEM, "Escudo", "SHIELD", ItemStatus.CONSUMED, "ord-2305", "chl-450",
                        Instant.parse("2026-09-19T20:22:05Z"), CREATED)), 0, 20, 8, 1));

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content[0].item_instance_id").value(ITEM.toString()))
                .andExpect(jsonPath("$.content[0].status").value("CONSUMED"))
                .andExpect(jsonPath("$.content[0].order_id").value("ord-2305"))
                .andExpect(jsonPath("$.content[0].consumed_challenge_id").value("chl-450"))
                .andExpect(jsonPath("$.content[0].consumed_datetime").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.content[0].created_datetime").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.page").value(0))
                .andExpect(jsonPath("$.size").value(20))
                .andExpect(jsonPath("$.totalElements").doesNotExist())
                .andExpect(jsonPath("$.total_elements").value(8))
                .andExpect(jsonPath("$.total_pages").value(1))
                .andExpect(jsonPath("$.student_id").doesNotExist());
    }

    @Test
    void equipSummaryMatchesTheContractOfTheModel() throws Exception {
        when(inventory.getEquipSummary("00000000-0000-4000-8000-0000000000a1", "course-1"))
                .thenReturn(new EquipSummaryResponse(2, 0, new BigDecimal("850.00"), List.of(
                        new EquipSummaryItem(ITEM, "cat-42", "Escudo", "SHIELD", "ABSORB_FAILURE",
                                ApplicableChallengeScope.PRACTICAL_ONLY, ItemStatus.EQUIPPED, 2, 1, EquipmentRow.PRACTICAL, true))));

        mvc.perform(asServiceWithAccountRead("roadmap", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(2))
                .andExpect(jsonPath("$.reserved_lives").value(0))
                .andExpect(jsonPath("$.available_balance").value(850.00))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].item_instance_id").value(ITEM.toString()))
                .andExpect(jsonPath("$.items[0].catalog_item_id").value("cat-42"))
                .andExpect(jsonPath("$.items[0].item_name").value("Escudo"))
                .andExpect(jsonPath("$.items[0].item_type").value("SHIELD"))
                .andExpect(jsonPath("$.items[0].item_effect").value("ABSORB_FAILURE"))
                .andExpect(jsonPath("$.items[0].applicable_challenge_scope").value("PRACTICAL_ONLY"))
                .andExpect(jsonPath("$.items[0].status").value("EQUIPPED"))
                .andExpect(jsonPath("$.items[0].max_charges").value(2))
                .andExpect(jsonPath("$.items[0].equipped_row").value("PRACTICAL"))
                .andExpect(jsonPath("$.items[0].remaining_uses").value(1))
                .andExpect(jsonPath("$.studentId").doesNotExist())
                .andExpect(jsonPath("$.student_id").doesNotExist());
    }

    private static List<String> allRoutes() {
        return List.of(BASE + "/me/items", BASE + "/00000000-0000-4000-8000-0000000000a1/items", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history",
                BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary");
    }

    private static ItemHistoryPageResponse emptyPage() {
        return new ItemHistoryPageResponse(List.of(), 0, 20, 0, 0);
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }

    private static MockHttpServletRequestBuilder asServiceWithAccountRead(String serviceId, String path) {
        return asServiceWithScope(serviceId, ServiceScopes.ACCOUNT_READ, path);
    }

    private static MockHttpServletRequestBuilder asServiceWithScope(String serviceId, String scope, String path) {
        return get(path).header("X-Principal-Type", "service").header("X-Service-Id", serviceId).header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS," + scope);
    }

    private static MockHttpServletRequestBuilder asService(String serviceId, String path) {
        return get(path).header("X-Principal-Type", "service").header("X-Service-Id", serviceId).header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID)
                .header("X-Service-Scopes", "MS");
    }
}
