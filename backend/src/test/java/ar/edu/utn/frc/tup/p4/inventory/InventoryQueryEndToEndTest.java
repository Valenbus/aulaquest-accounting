package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.entity.inventory.EquipmentRow;
import ar.edu.utn.frc.tup.p4.configs.ServiceScopes;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemSnapshot;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.InventoryItemEntity;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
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
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.matchesPattern;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * The whole path with nothing mocked but the account of Persona 1: the gateway headers, the real
 * security chain, the controller, the real use case, the real identity adapter and the real
 * repository over H2.
 */
@SpringBootTest(properties = "app.inventory.queries.enabled=true")
class InventoryQueryEndToEndTest {

    private static final String BASE = "/api/accounting/courses/course-1/accounts";
    private static final String ISO_INSTANT = "^\\d{4}-\\d{2}-\\d{2}T\\d{2}:\\d{2}:\\d{2}(\\.\\d+)?Z$";
    /** The gateway identity filter only accepts a UUID as X-User-Id: every caller below has a valid one. */
    private static final String STUDENT = "00000000-0000-4000-8000-0000000000a1";
    private static final String OTHER_STUDENT = "00000000-0000-4000-8000-0000000000a2";
    private static final String TEACHER = "00000000-0000-4000-8000-0000000000b1";
    private static final String ADMIN = "00000000-0000-4000-8000-0000000000ad";
    /** A student that has no account. */
    private static final String GHOST = "00000000-0000-4000-8000-0000000000ff";

    @Autowired
    private WebApplicationContext context;
    @Autowired
    private InventoryItemRepository repository;
    @Autowired
    private PlatformTransactionManager transactionManager;
    @MockitoBean
    private InventoryAccountPort accountPort;

    private MockMvc mvc;
    private TransactionTemplate transaction;
    private UUID accountId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context)
                .addFilters(context.getBean("springSecurityFilterChain", Filter.class)).build();
        transaction = new TransactionTemplate(transactionManager);
        accountId = UUID.randomUUID();
        when(accountPort.findOptionalByKey(STUDENT, "course-1")).thenReturn(Optional.of(
                new InventoryAccountHandleStub(accountId, STUDENT, "course-1", true, 3, 1,
                        new BigDecimal("1000.00"), new BigDecimal("150.00"))));
    }

    @Test
    void aStudentSeesTheirOwnItemsFromTheDatabaseAndNobodyElses() throws Exception {
        insert(accountId, "ord-1", false);
        insert(accountId, "ord-2", true);
        insert(UUID.randomUUID(), "ord-of-someone-else", false);

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[*].status", containsInAnyOrder("AVAILABLE", "EQUIPPED")))
                .andExpect(jsonPath("$.items[0].item_name").value("Escudo"))
                .andExpect(jsonPath("$.items[0].item_type").value("SHIELD"))
                .andExpect(jsonPath("$.items[0].created_datetime").value(matchesPattern(ISO_INSTANT)))
                .andExpect(jsonPath("$.items[0].max_charges").value(1))
                .andExpect(jsonPath("$.items[0].remaining_uses").value(1))
                .andExpect(jsonPath("$.items[0].maxCharges").doesNotExist())
                .andExpect(jsonPath("$.items[0].remainingUses").doesNotExist())
                .andExpect(jsonPath("$.items[0].student_id").doesNotExist());
    }

    @Test
    void theItemsRoutesReturnTheCatalogItemTheEffectAndTheScopeFromTheDatabase() throws Exception {
        insertWithScope(accountId, "ord-scoped", ApplicableChallengeScope.PRACTICAL_ONLY);
        insertWithScope(accountId, "ord-unscoped", ApplicableChallengeScope.ALL);
        String practical = "$.items[?(@.applicable_challenge_scope == 'PRACTICAL_ONLY')]";

        for (var request : List.of(asUser(STUDENT, "ALUMNO", BASE + "/me/items"),
                asUser(ADMIN, "ADMIN", BASE + "/" + STUDENT + "/items"))) {
            mvc.perform(request)
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.items", hasSize(2)))
                    .andExpect(jsonPath(practical + ".catalog_item_id").value("ITEM-PLACEHOLDER-1"))
                    .andExpect(jsonPath(practical + ".item_effect").value("ABSORB_FAILURE"))
                    .andExpect(jsonPath("$.items[?(@.applicable_challenge_scope == 'ALL')].item_effect")
                            .value("ABSORB_FAILURE"))
                    .andExpect(jsonPath("$.items[0].applicableChallengeScope").doesNotExist())
                    .andExpect(jsonPath("$.items[0].catalogItemId").doesNotExist());
        }
    }

    @Test
    void anAdministratorSeesTheSameChargesOnTheItemsRouteAndASpentItemHasNoneLeft() throws Exception {
        insert(accountId, "ord-available", false);
        insertConsumed(accountId, "ord-spent", "chl-450");

        mvc.perform(asUser(ADMIN, "ADMIN", BASE + "/" + STUDENT + "/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(2)))
                .andExpect(jsonPath("$.items[?(@.status == 'AVAILABLE')].max_charges").value(1))
                .andExpect(jsonPath("$.items[?(@.status == 'AVAILABLE')].remaining_uses").value(1))
                .andExpect(jsonPath("$.items[?(@.status == 'CONSUMED')].max_charges").value(1))
                .andExpect(jsonPath("$.items[?(@.status == 'CONSUMED')].remaining_uses").value(0));
    }

    @Test
    void aStudentWithoutItemsGetsAnEmptyList() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/me/items"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items", hasSize(0)));
    }

    @Test
    void aStudentReadsTheirOwnEquipSummaryWithTheLivesOfTheAccount() throws Exception {
        insert(accountId, "ord-1", true);

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(3))
                .andExpect(jsonPath("$.reserved_lives").value(1))
                .andExpect(jsonPath("$.available_balance").value(850.00))
                .andExpect(jsonPath("$.items", hasSize(1)))
                .andExpect(jsonPath("$.items[0].status").value("EQUIPPED"));
    }

    @Test
    void theEquipSummaryJsonIsSnakeCaseWithTheBalanceKeepingItsDecimalsAndTheScope() throws Exception {
        insert(accountId, "ord-1", true);

        String body = mvc.perform(get(BASE + "/" + STUDENT + "/equip-summary").header("X-Principal-Type", "service")
                        .header("X-Service-Id", "roadmap").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-Service-Scopes", "MS," + ServiceScopes.ACCOUNT_READ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.available_balance").value(850.00))
                .andExpect(jsonPath("$.items[0].catalog_item_id").value("ITEM-PLACEHOLDER-1"))
                .andExpect(jsonPath("$.items[0].item_effect").value("ABSORB_FAILURE"))
                .andExpect(jsonPath("$.items[0].applicable_challenge_scope").value("ALL"))
                .andExpect(jsonPath("$.items[0].max_charges").value(1))
                .andExpect(jsonPath("$.items[0].remaining_uses").value(1))
                .andExpect(jsonPath("$.availableBalance").doesNotExist())
                .andExpect(jsonPath("$.items[0].catalogItemId").doesNotExist())
                .andExpect(jsonPath("$.items[0].maxCharges").doesNotExist())
                .andExpect(jsonPath("$.items[0].remainingUses").doesNotExist())
                .andReturn().getResponse().getContentAsString();

        // jsonPath reads every number as a double: the raw text shows the real numeric format.
        assertTrue(body.contains("\"available_balance\":850.00"), body);
    }

    @Test
    void aCallerWithoutPermissionGets403WithNoBalanceAndLearnsNothingAboutTheAccount() throws Exception {
        // Another student's account exists and has a balance; the ghost has no account at all.
        when(accountPort.findOptionalByKey(OTHER_STUDENT, "course-1")).thenReturn(Optional.of(
                new InventoryAccountHandleStub(UUID.randomUUID(), OTHER_STUDENT, "course-1", true, 2, 0,
                        new BigDecimal("500.00"), BigDecimal.ZERO)));
        when(accountPort.findOptionalByKey(GHOST, "course-1")).thenReturn(Optional.empty());

        String studentOnAnotherAccount = mvc.perform(asUser(STUDENT, "ALUMNO",
                        BASE + "/" + OTHER_STUDENT + "/equip-summary"))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        String studentOnAGhost = mvc.perform(asUser(STUDENT, "ALUMNO", BASE + "/" + GHOST + "/equip-summary"))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();
        String teacherOnARealAccount = mvc.perform(asUser(TEACHER, "PROFESOR",
                        BASE + "/" + STUDENT + "/equip-summary"))
                .andExpect(status().isForbidden()).andReturn().getResponse().getContentAsString();

        // No balance in any rejection, and nothing of any account was looked up before authorizing.
        assertFalse(studentOnAnotherAccount.contains("available_balance"), studentOnAnotherAccount);
        assertFalse(studentOnAnotherAccount.contains("availableBalance"), studentOnAnotherAccount);
        assertFalse(studentOnAGhost.contains("available_balance"), studentOnAGhost);
        assertFalse(studentOnAGhost.contains("availableBalance"), studentOnAGhost);
        assertFalse(teacherOnARealAccount.contains("available_balance"), teacherOnARealAccount);
        assertFalse(teacherOnARealAccount.contains("availableBalance"), teacherOnARealAccount);
        verify(accountPort, never()).findOptionalByKey(eq(OTHER_STUDENT), any());
        verify(accountPort, never()).findOptionalByKey(eq(GHOST), any());
        verify(accountPort, never()).findOptionalByKey(eq(STUDENT), any());

        // Contrast: an administrator is allowed, reaches the lookup and gets 404 for the missing account.
        // So the 403 above for the same ghost came from the authorization, not from the account missing.
        mvc.perform(asUser(ADMIN, "ADMIN", BASE + "/" + GHOST + "/equip-summary"))
                .andExpect(status().isNotFound());
    }

    @Test
    void aStudentAskingForAnotherStudentIs403AndNoAccountIsLookedUp() throws Exception {
        mvc.perform(asUser(STUDENT, "ALUMNO", BASE + "/" + OTHER_STUDENT + "/equip-summary"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.error").value("ACCESS_FORBIDDEN"));

        verify(accountPort, never()).findOptionalByKey(eq(OTHER_STUDENT), any());
    }

    @Test
    void aServiceIdentityReadsTheEquipSummaryOfAnyStudent() throws Exception {
        insert(accountId, "ord-1", false);

        mvc.perform(get(BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary").header("X-Principal-Type", "service")
                        .header("X-Service-Id", "roadmap").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-Service-Scopes", "MS," + ServiceScopes.ACCOUNT_READ))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.current_lives").value(3))
                .andExpect(jsonPath("$.items", hasSize(1)));
    }

    @Test
    void anAdministratorSeesTheHistoryWithTheConsumptionFields() throws Exception {
        insert(accountId, "ord-available", false);
        insertConsumed(accountId, "ord-2305", "chl-450");

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total_elements").value(2))
                .andExpect(jsonPath("$.total_pages").value(1))
                .andExpect(jsonPath("$.content[?(@.status == 'CONSUMED')].order_id").value("ord-2305"))
                .andExpect(jsonPath("$.content[?(@.status == 'CONSUMED')].consumed_challenge_id").value("chl-450"))
                .andExpect(jsonPath("$.content[?(@.status == 'CONSUMED')].consumed_datetime")
                        .value(hasItem(matchesPattern(ISO_INSTANT))));
    }

    @Test
    void theHistoryIsPagedByTheRealUseCase() throws Exception {
        insert(accountId, "ord-1", false);
        insert(accountId, "ord-2", false);
        insert(accountId, "ord-3", false);

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("page", "1").param("size", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.content", hasSize(1)))
                .andExpect(jsonPath("$.page").value(1))
                .andExpect(jsonPath("$.size").value(2))
                .andExpect(jsonPath("$.total_elements").value(3))
                .andExpect(jsonPath("$.total_pages").value(2));
    }

    // B14: a page past any row is an empty page with the real total, as in every paginated endpoint.
    @Test
    void aPagePastAnyRowIsAnEmptyPageInTheHistoryAndTheMovements() throws Exception {
        insert(accountId, "ord-1", false);
        insert(accountId, "ord-2", false);
        insert(accountId, "ord-3", false);
        String student = BASE + "/00000000-0000-4000-8000-0000000000a1";

        for (String route : new String[] {"/items-history", "/items-movements"}) {
            mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", student + route)
                            .param("page", "21474837").param("size", "100"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.content", hasSize(0)))
                    .andExpect(jsonPath("$.page").value(21474837));
        }
    }

    @Test
    void theRealUseCaseRejectsAPageOrSizeOutOfRange() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("size", "101"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("size"))
                .andExpect(jsonPath("$.errors[0].code").value("VALIDATION_OUT_OF_RANGE"))
                .andExpect(jsonPath("$.errors[0].params.max").value(100));
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history").param("page", "-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.error").value("INVALID_QUERY"))
                .andExpect(jsonPath("$.errors[0].field").value("page"))
                .andExpect(jsonPath("$.errors[0].params.min").value(0));
    }

    @Test
    void anAccountThatDoesNotExistIs404() throws Exception {
        when(accountPort.findOptionalByKey("ghost", "course-1")).thenReturn(Optional.empty());

        mvc.perform(asUser("00000000-0000-4000-8000-0000000000ad", "ADMIN", BASE + "/ghost/items"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.error").value("ACCOUNT_NOT_FOUND"));
    }

    @Test
    void anAdministratorQueryLeavesOneAuditLineWithTheRealActorAndTheAccount() throws Exception {
        insert(accountId, "ord-1", false);
        insert(accountId, "ord-2", true);

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            mvc.perform(asUser(ADMIN, "ADMIN", BASE + "/" + STUDENT + "/items")).andExpect(status().isOk());
            logged = captured.lines("ITEMS_QUERY");
        }

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("USER", fields.get("actorType"));
        assertEquals(ADMIN, fields.get("actor"));
        assertEquals("ADMIN", fields.get("role"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(accountId.toString(), fields.get("accountId"));
        assertEquals(STUDENT, fields.get("studentId"));
        assertEquals("course-1", fields.get("courseId"));
        assertEquals("2", fields.get("items"));
    }

    @Test
    void aQueryOfAnAccountThatDoesNotExistIs404AndAuditedAsRejected() throws Exception {
        when(accountPort.findOptionalByKey(GHOST, "course-1")).thenReturn(Optional.empty());

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            mvc.perform(asUser(ADMIN, "ADMIN", BASE + "/" + GHOST + "/items")).andExpect(status().isNotFound());
            logged = captured.lines("ITEMS_QUERY");
        }

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals(ADMIN, fields.get("actor"));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
        assertEquals("-", fields.get("accountId"));
    }

    @Test
    void theStudentRouteAndTheForbiddenCallsLeaveNoItemsQueryAuditLine() throws Exception {
        insert(accountId, "ord-1", false);

        List<String> logged;
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            mvc.perform(asUser(STUDENT, "ALUMNO", BASE + "/me/items")).andExpect(status().isOk());
            mvc.perform(asUser(STUDENT, "ALUMNO", BASE + "/" + STUDENT + "/items")).andExpect(status().isForbidden());
            mvc.perform(asUser(TEACHER, "PROFESOR", BASE + "/" + STUDENT + "/items")).andExpect(status().isForbidden());
            logged = captured.lines("ITEMS_QUERY");
        }

        assertTrue(logged.isEmpty());
    }

    @Test
    void aTeacherIsRejectedBeforeAnythingIsRead() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000b1", "PROFESOR", BASE + "/00000000-0000-4000-8000-0000000000a1/equip-summary")).andExpect(status().isForbidden());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000b1", "PROFESOR", BASE + "/00000000-0000-4000-8000-0000000000a1/items")).andExpect(status().isForbidden());

        verifyNoInteractions(accountPort);
    }

    @Test
    void aStudentCannotUseTheAdminRouteEvenForTheirOwnId() throws Exception {
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/items")).andExpect(status().isForbidden());
        mvc.perform(asUser("00000000-0000-4000-8000-0000000000a1", "ALUMNO", BASE + "/00000000-0000-4000-8000-0000000000a1/items-history")).andExpect(status().isForbidden());

        verifyNoInteractions(accountPort);
    }

    private void insert(UUID account, String orderId, boolean equipped) {
        InventoryItemEntity item = newItem(account, orderId);
        transaction.executeWithoutResult(status -> {
            repository.insert(item);
            if (equipped) {
                item.equip(EquipmentRow.PRACTICAL);
            }
        });
    }

    private void insertWithScope(UUID account, String orderId, ApplicableChallengeScope scope) {
        InventoryItemEntity item = InventoryItemEntity.create(account, "e2e-test",
                new ItemSnapshot("ITEM-PLACEHOLDER-1", "Escudo", "SHIELD", "ABSORB_FAILURE", scope, orderId, 1, null, null, null, null, true));
        transaction.executeWithoutResult(status -> repository.insert(item));
    }

    private void insertConsumed(UUID account, String orderId, String challengeId) {
        InventoryItemEntity item = newItem(account, orderId);
        transaction.executeWithoutResult(status -> {
            repository.insert(item);
            item.equip(EquipmentRow.PRACTICAL);
            item.reserve(challengeId);
            item.resolve(challengeId, true, Instant.now());
        });
    }

    private static InventoryItemEntity newItem(UUID account, String orderId) {
        return InventoryItemEntity.create(account, "e2e-test",
                new ItemSnapshot("ITEM-PLACEHOLDER-1", "Escudo", "SHIELD", "ABSORB_FAILURE", ApplicableChallengeScope.ALL, orderId, 1, null, null, null, null, true));
    }

    private static MockHttpServletRequestBuilder asUser(String userId, String roles, String path) {
        return get(path).header("X-Principal-Type", "user").header("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID).header("X-User-Id", userId).header("X-User-Roles", roles);
    }
}
