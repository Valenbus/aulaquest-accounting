package ar.edu.utn.frc.tup.p4.inventory;

import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.DecisionLogger;
import ar.edu.utn.frc.tup.p4.authz.LegacyAuthorization;
import ar.edu.utn.frc.tup.p4.authz.PermissionCache;
import ar.edu.utn.frc.tup.p4.authz.PermissionEvaluator;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ApplicableChallengeScope;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryHistoryPage;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemHistoryView;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemView;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.impl.inventory.InventoryQueryServiceImpl;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import ar.edu.utn.frc.tup.p4.support.AuditLogCapture;
import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** Inventory queries: who may ask, what they get, and that nothing is read before authorizing. */
class InventoryQueryServiceImplTest {

    private static final UUID ACCOUNT = UUID.randomUUID();
    private static final String STUDENT = "student-1";
    private static final String OTHER_STUDENT = "student-2";
    private static final String COURSE = "course-1";
    private static final Instant CREATED = Instant.parse("2026-09-10T09:00:00Z");

    private final InventoryItemRepository repository = mock(InventoryItemRepository.class);
    private final InventoryAccountPort accountPort = mock(InventoryAccountPort.class);
    private final InventoryIdentityPort identityPort = mock(InventoryIdentityPort.class);
    private final AuthzProperties authzProperties = new AuthzProperties();
    private final PermissionEvaluator permissionEvaluator = new PermissionEvaluator(authzProperties,
            new PermissionCache(userId -> null, Clock.systemUTC(), authzProperties.getCache()),
            LegacyAuthorization.headerRoles(), new DecisionLogger());
    private final InventoryQueryServiceImpl service =
            new InventoryQueryServiceImpl(repository, accountPort, identityPort, new AuditLogger(),
                    permissionEvaluator, authzProperties);

    @AfterEach
    void clearRequestContext() {
        RequestContextHolder.resetRequestAttributes();
    }

    // ---- /me ------------------------------------------------------------------------------------

    @Test
    void myInventoryUsesTheAuthenticatedStudentAndNeverAParameter() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.AVAILABLE)));

        InventoryResponse response = service.getMyInventory(COURSE);

        assertEquals(1, response.items().size());
        verify(accountPort).findOptionalByKey(STUDENT, COURSE);
    }

    @Test
    void myInventoryCarriesTheCatalogItemTheEffectAndTheScopeOfEachItem() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(
                view(ItemStatus.EQUIPPED, "cat-42", "ABSORB_FAILURE", ApplicableChallengeScope.THEORETICAL_ONLY, 2, 2),
                view(ItemStatus.AVAILABLE, "cat-43", "BOOST_XP", null, 3, 3)));

        List<InventoryItemResponse> items = service.getMyInventory(COURSE).items();

        assertEquals("cat-42", items.get(0).catalogItemId());
        assertEquals("ABSORB_FAILURE", items.get(0).itemEffect());
        assertEquals(ApplicableChallengeScope.THEORETICAL_ONLY, items.get(0).applicableChallengeScope());
        assertEquals("cat-43", items.get(1).catalogItemId());
        assertEquals("BOOST_XP", items.get(1).itemEffect());
        assertNull(items.get(1).applicableChallengeScope());
    }

    @Test
    void theAdministratorSeesTheSameCatalogEffectAndScopeOfAnotherStudent() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(OTHER_STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(
                view(ItemStatus.RESERVED, "cat-44", "BOOST_COINS", ApplicableChallengeScope.ALL, 1, 1)));

        InventoryItemResponse item = service.getInventory(OTHER_STUDENT, COURSE).items().get(0);

        assertEquals("cat-44", item.catalogItemId());
        assertEquals("BOOST_COINS", item.itemEffect());
        assertEquals(ApplicableChallengeScope.ALL, item.applicableChallengeScope());
    }

    @Test
    void myInventoryCarriesTheChargesOfEachItem() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(
                view(ItemStatus.AVAILABLE, "cat-42", "ABSORB_FAILURE", null, 3, 2)));

        InventoryItemResponse item = service.getMyInventory(COURSE).items().get(0);

        assertEquals(3, item.maxCharges());
        assertEquals(2, item.remainingUses());
    }

    @Test
    void theInventoryOfAnotherStudentCarriesTheSameChargesForAnAdministrator() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(OTHER_STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(
                view(ItemStatus.CONSUMED, "cat-42", "ABSORB_FAILURE", null, 1, 0)));

        InventoryItemResponse item = service.getInventory(OTHER_STUDENT, COURSE).items().get(0);

        assertEquals(1, item.maxCharges());
        assertEquals(0, item.remainingUses());
    }

    @Test
    void myInventoryUsesTheAuthenticatedSubjectWithoutRepeatingTheControllerRoleCheck() {
        actsAs("someone", InventoryRole.ADMIN);
        accountExists("someone", true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        assertTrue(service.getMyInventory(COURSE).items().isEmpty());
        verify(accountPort).findOptionalByKey("someone", COURSE);
    }

    @Test
    void aRequestWithoutIdentityIsDeniedAndReadsNothing() {
        when(identityPort.currentActor()).thenReturn(Optional.empty());

        assertThrows(InventoryAccessDeniedException.class, () -> service.getMyInventory(COURSE));
        assertThrows(InventoryAccessDeniedException.class, () -> service.getInventory(STUDENT, COURSE));
        assertThrows(InventoryAccessDeniedException.class, () -> service.getItemHistory(STUDENT, COURSE, 0, 20));
        assertThrows(InventoryAccessDeniedException.class, () -> service.getEquipSummary(STUDENT, COURSE));
        verifyNoInteractions(accountPort, repository);
    }

    // ---- items and items-history (ADMIN only) ---------------------------------------------------

    @Test
    void anAdministratorReadsTheInventoryOfAnyStudent() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(OTHER_STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.EQUIPPED)));

        InventoryResponse response = service.getInventory(OTHER_STUDENT, COURSE);

        assertEquals(1, response.items().size());
        verify(accountPort).findOptionalByKey(OTHER_STUDENT, COURSE);
    }

    @Test
    void theInventoryShowsItemsInEveryState() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.AVAILABLE),
                view(ItemStatus.EQUIPPED), view(ItemStatus.RESERVED), view(ItemStatus.CONSUMED)));

        InventoryResponse response = service.getInventory(STUDENT, COURSE);

        assertEquals(List.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED, ItemStatus.RESERVED, ItemStatus.CONSUMED),
                response.items().stream().map(item -> item.status()).toList());
    }

    @Test
    void anAccountWithoutItemsGivesAnEmptyListNotAnError() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        assertTrue(service.getInventory(STUDENT, COURSE).items().isEmpty());
    }

    @Test
    void anInactiveAccountIsStillReadable() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, false);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.AVAILABLE)));

        assertEquals(1, service.getInventory(STUDENT, COURSE).items().size());
    }

    @Test
    void aMissingAccountIsNotFoundNotAnEmptyList() {
        actsAs("admin-1", InventoryRole.ADMIN);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        assertThrows(AccountNotFoundException.class, () -> service.getInventory(STUDENT, COURSE));
        verify(repository, never()).findViewsByAccountId(any());
    }

    @Test
    void aDatabaseFailureIsNotPresentedAsAnEmptyCollection() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenThrow(new IllegalStateException("database down"));

        assertThrows(IllegalStateException.class, () -> service.getInventory(STUDENT, COURSE));
    }

    @Test
    void theHistoryReportsThePageAndHowManyPagesThereAre() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 1, 20))
                .thenReturn(new InventoryHistoryPage(List.of(historyView()), 45));

        ItemHistoryPageResponse response = service.getItemHistory(STUDENT, COURSE, 1, 20);

        assertEquals(1, response.page());
        assertEquals(20, response.size());
        assertEquals(45, response.totalElements());
        assertEquals(3, response.totalPages());
        ItemHistoryEntryResponse entry = response.content().get(0);
        assertEquals("ord-2305", entry.orderId());
        assertEquals("chl-450", entry.consumedChallengeId());
        assertEquals(ItemStatus.CONSUMED, entry.status());
    }

    @Test
    void theHistoryQueryIsRecordedInTheAuditLog() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenReturn(new InventoryHistoryPage(List.of(), 0));

        List<String> logged = captureAuditLog(() -> service.getItemHistory(STUDENT, COURSE, 0, 20));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("USER", fields.get("actorType"));
        assertEquals("admin-1", fields.get("actor"));
        assertEquals("ADMIN", fields.get("role"));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(STUDENT, fields.get("studentId"));
        assertEquals(COURSE, fields.get("courseId"));
    }

    @Test
    void aHistoryQueryWithAnInvalidPageIsAuditedAsRejected() {
        actsAs("admin-1", InventoryRole.ADMIN);

        List<String> logged = captureAuditLog(() -> assertThrows(InvalidInventoryQueryException.class,
                () -> service.getItemHistory(STUDENT, COURSE, -1, 20)));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("INVALID_QUERY", fields.get("reason"));
    }

    @Test
    void aHistoryQueryThatFailsIsNotAuditedAsASuccess() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenThrow(new IllegalStateException("database down"));

        List<String> logged = captureAuditLog(() -> assertThrows(IllegalStateException.class,
                () -> service.getItemHistory(STUDENT, COURSE, 0, 20)));

        assertTrue(logged.isEmpty());
    }

    @Test
    void aHistoryQueryWithoutAccountIsAuditedAsRejected() {
        actsAs("admin-1", InventoryRole.ADMIN);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        List<String> logged = captureAuditLog(() -> assertThrows(AccountNotFoundException.class,
                () -> service.getItemHistory(STUDENT, COURSE, 0, 20)));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("admin-1", fields.get("actor"));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
        assertEquals("-", fields.get("accountId"));
        assertEquals(STUDENT, fields.get("studentId"));
        assertEquals(COURSE, fields.get("courseId"));
        verify(repository, never()).findHistoryByAccountId(any(), anyInt(), anyInt());
    }

    @Test
    void anAdministratorQueryOfTheInventoryIsRecordedInTheAuditLog() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(
                view(ItemStatus.AVAILABLE), view(ItemStatus.EQUIPPED)));

        List<String> logged = captureAudit("ITEMS_QUERY", () -> service.getInventory(STUDENT, COURSE));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("USER", fields.get("actorType"));
        assertEquals("admin-1", fields.get("actor"));
        assertEquals("ADMIN", fields.get("role"));
        assertEquals(ACCOUNT.toString(), fields.get("accountId"));
        assertEquals("SUCCESS", fields.get("result"));
        assertEquals(STUDENT, fields.get("studentId"));
        assertEquals(COURSE, fields.get("courseId"));
        assertEquals("2", fields.get("items"));
    }

    // ---- status filter of the inventory ---------------------------------------------------------

    @Test
    void theStatusFilterAsksTheRepositoryForThoseStatesOnly() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        Set<ItemStatus> wanted = Set.of(ItemStatus.AVAILABLE, ItemStatus.EQUIPPED, ItemStatus.RESERVED);
        when(repository.findViewsByAccountId(ACCOUNT, wanted)).thenReturn(List.of(view(ItemStatus.EQUIPPED)));

        InventoryResponse response = service.getMyInventory(COURSE, List.of("AVAILABLE", "EQUIPPED", " RESERVED"));

        assertEquals(1, response.items().size());
        verify(repository, never()).findViewsByAccountId(ACCOUNT);
    }

    @Test
    void withoutAStatusFilterEveryStateButRevokedIsListed() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.CONSUMED)));

        assertEquals(1, service.getMyInventory(COURSE, null).items().size());
        assertEquals(1, service.getMyInventory(COURSE, List.of()).items().size());
        verify(repository, never()).findViewsByAccountId(any(), any());
    }

    @Test
    void anUnknownOrRevokedStatusIsABadRequestNamingTheParameter() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);

        for (List<String> statuses : List.of(List.of("REVOKED"), List.of("AVAILABLE", "lost"),
                Arrays.asList("AVAILABLE", null))) {
            InvalidInventoryQueryException error = assertThrows(InvalidInventoryQueryException.class,
                    () -> service.getMyInventory(COURSE, statuses));
            assertEquals("status", error.getFieldErrors().get(0).field());
        }
        verifyNoInteractions(repository);
    }

    @Test
    void anAdministratorQueryWithAnUnknownStatusIsAuditedAsRejected() {
        actsAs("admin-1", InventoryRole.ADMIN);

        List<String> logged = captureAudit("ITEMS_QUERY", () -> assertThrows(InvalidInventoryQueryException.class,
                () -> service.getInventory(OTHER_STUDENT, COURSE, List.of("lost"))));

        assertEquals(1, logged.size());
        assertEquals("INVALID_QUERY", AuditLogCapture.fields(logged.get(0)).get("reason"));
        verifyNoInteractions(repository);
    }

    @Test
    void anInventoryQueryWithoutStudentIsAuditedAsRejected() {
        actsAs("admin-1", InventoryRole.ADMIN);

        List<String> logged = captureAudit("ITEMS_QUERY", () -> assertThrows(InvalidInventoryQueryException.class,
                () -> service.getInventory(" ", COURSE)));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("INVALID_QUERY", fields.get("reason"));
        assertEquals("-", fields.get("accountId"));
        verify(repository, never()).findViewsByAccountId(any());
    }

    @Test
    void anInventoryQueryWithoutAccountIsAuditedAsRejected() {
        actsAs("admin-1", InventoryRole.ADMIN);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        List<String> logged = captureAudit("ITEMS_QUERY", () -> assertThrows(AccountNotFoundException.class,
                () -> service.getInventory(STUDENT, COURSE)));

        assertEquals(1, logged.size());
        Map<String, String> fields = AuditLogCapture.fields(logged.get(0));
        assertEquals("admin-1", fields.get("actor"));
        assertEquals("REJECTED", fields.get("result"));
        assertEquals("ACCOUNT_NOT_FOUND", fields.get("reason"));
        assertEquals("-", fields.get("accountId"));
        assertEquals(STUDENT, fields.get("studentId"));
        assertEquals(COURSE, fields.get("courseId"));
        verify(repository, never()).findViewsByAccountId(any());
    }

    @Test
    void anInventoryQueryThatFailsIsNotAuditedAsASuccess() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenThrow(new IllegalStateException("database down"));

        List<String> logged = captureAudit("ITEMS_QUERY", () -> assertThrows(IllegalStateException.class,
                () -> service.getInventory(STUDENT, COURSE)));

        assertTrue(logged.isEmpty());
    }

    @Test
    void theStudentOwnInventoryLeavesNoAuditLine() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.AVAILABLE)));

        List<String> logged = captureAudit("ITEMS_QUERY", () -> service.getMyInventory(COURSE));

        assertTrue(logged.isEmpty());
    }

    private List<String> captureAudit(String action, Runnable body) {
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            body.run();
            return captured.lines(action);
        }
    }

    /**
     * Runs {@code action} capturing the audit lines of the history query, independent of
     * whatever the suite's root level is at this point (another {@code @SpringBootTest}
     * may have already lowered it to WARN in this same JVM).
     */
    private List<String> captureAuditLog(Runnable action) {
        try (AuditLogCapture captured = AuditLogCapture.start()) {
            action.run();
            return captured.lines("ITEMS_HISTORY_QUERY");
        }
    }

    @Test
    void anEmptyHistoryHasZeroPages() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenReturn(new InventoryHistoryPage(List.of(), 0));

        ItemHistoryPageResponse response = service.getItemHistory(STUDENT, COURSE, 0, 20);

        assertTrue(response.content().isEmpty());
        assertEquals(0, response.totalPages());
    }

    @Test
    void anExactMultipleOfThePageSizeDoesNotAddAnExtraPage() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenReturn(new InventoryHistoryPage(List.of(), 40));

        assertEquals(2, service.getItemHistory(STUDENT, COURSE, 0, 20).totalPages());
    }

    @Test
    void anInvalidPageOrSizeIsRejectedBeforeAnythingIsRead() {
        actsAs("admin-1", InventoryRole.ADMIN);

        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(STUDENT, COURSE, -1, 20));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(STUDENT, COURSE, 0, 0));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(STUDENT, COURSE, 0, 101));
        verifyNoInteractions(accountPort, repository);
    }

    @Test
    void theLargestAllowedPageSizeIsAccepted() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 100)).thenReturn(new InventoryHistoryPage(List.of(), 0));

        assertEquals(100, service.getItemHistory(STUDENT, COURSE, 0, 100).size());
    }

    @Test
    void authorizationComesBeforeValidationSoADeniedCallerLearnsNothing() {
        when(identityPort.currentActor()).thenReturn(Optional.empty());

        assertThrows(InventoryAccessDeniedException.class, () -> service.getItemHistory(STUDENT, COURSE, -1, 0));
    }

    // ---- equip-summary --------------------------------------------------------------------------

    @Test
    void equipSummaryAllowsAnInternalServiceAndAnAdministratorForAnyStudent() {
        for (InventoryRole role : List.of(InventoryRole.MS, InventoryRole.ADMIN)) {
            actsAs("caller", role);
            accountExists(OTHER_STUDENT, true, 2, 1);
            when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.EQUIPPED)));

            EquipSummaryResponse response = service.getEquipSummary(OTHER_STUDENT, COURSE);

            assertEquals(2, response.currentLives());
            assertEquals(1, response.reservedLives());
            assertEquals(1, response.items().size());
        }
    }

    @Test
    void equipSummaryAllowsAStudentOnlyOnTheirOwnAccount() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        accountExists(STUDENT, true, 3, 0);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        assertEquals(3, service.getEquipSummary(STUDENT, COURSE).currentLives());
    }

    @Test
    void equipSummaryDeniesAStudentAskingForAnotherAndReadsNothing() {
        actsAs(STUDENT, InventoryRole.ALUMNO);

        assertThrows(InventoryAccessDeniedException.class, () -> service.getEquipSummary(OTHER_STUDENT, COURSE));
        verifyNoInteractions(accountPort, repository);
    }

    @Test
    void equipSummaryCarriesTheAvailableBalanceAndTheFieldsOfEachItem() {
        actsAs("caller", InventoryRole.MS);
        accountExists(STUDENT, true, 2, 1, new BigDecimal("1000.00"), new BigDecimal("150.00"));
        InventoryItemView shield = view(ItemStatus.EQUIPPED, "cat-42", "ABSORB_FAILURE",
                ApplicableChallengeScope.PRACTICAL_ONLY, 3, 2);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(shield, view(ItemStatus.AVAILABLE)));

        EquipSummaryResponse response = service.getEquipSummary(STUDENT, COURSE);

        assertEquals(new BigDecimal("850.00"), response.availableBalance());
        assertEquals(2, response.items().size());
        EquipSummaryItem first = response.items().get(0);
        assertEquals(shield.itemInstanceId(), first.itemInstanceId());
        assertEquals("cat-42", first.catalogItemId());
        assertEquals("ABSORB_FAILURE", first.itemEffect());
        assertEquals(ApplicableChallengeScope.PRACTICAL_ONLY, first.applicableChallengeScope());
        assertEquals(3, first.maxCharges());
        assertEquals(2, first.remainingUses());
        assertNull(response.items().get(1).applicableChallengeScope());
    }

    @Test
    void equipSummaryAvailableBalanceIsNotClampedWhenTheTotalIsNegative() {
        actsAs("caller", InventoryRole.MS);
        accountExists(STUDENT, true, 0, 0, new BigDecimal("-20.00"), new BigDecimal("0.00"));
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        assertEquals(new BigDecimal("-20.00"), service.getEquipSummary(STUDENT, COURSE).availableBalance());
    }

    @Test
    void equipSummaryDeniesTheCallerBeforeReadingTheBalanceOrEvenLookingTheAccountUp() {
        // The account exists and has a balance: a caller without permission must still learn nothing,
        // neither the balance nor that the account exists.
        accountExists(OTHER_STUDENT, true, 2, 1, new BigDecimal("1000.00"), new BigDecimal("150.00"));
        for (Runnable asUnauthorized : List.<Runnable>of(
                () -> actsAs(STUDENT, InventoryRole.ALUMNO),
                () -> actsAs("teacher-1", InventoryRole.PROFESOR))) {
            asUnauthorized.run();

            assertThrows(InventoryAccessDeniedException.class,
                    () -> service.getEquipSummary(OTHER_STUDENT, COURSE));
        }
        verify(accountPort, never()).findOptionalByKey(OTHER_STUDENT, COURSE);
        verifyNoInteractions(repository);
    }

    @Test
    void equipSummaryDeniesATeacherEvenOnAnyAccount() {
        actsAs("teacher-1", InventoryRole.PROFESOR);

        assertThrows(InventoryAccessDeniedException.class, () -> service.getEquipSummary(STUDENT, COURSE));
        verifyNoInteractions(accountPort, repository);
    }

    @Test
    void equipSummaryShowsItemsInEveryState() {
        actsAs("caller", InventoryRole.MS);
        accountExists(STUDENT, true, 1, 0);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of(view(ItemStatus.AVAILABLE),
                view(ItemStatus.EQUIPPED), view(ItemStatus.RESERVED), view(ItemStatus.CONSUMED)));

        assertEquals(4, service.getEquipSummary(STUDENT, COURSE).items().size());
    }

    @Test
    void equipSummaryReadsTheLivesAtEveryQueryWithoutCachingThem() {
        actsAs("caller", InventoryRole.MS);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(
                Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COURSE, true, 3, 0)),
                Optional.of(new InventoryAccountHandleStub(ACCOUNT, STUDENT, COURSE, true, 2, 1)));
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        EquipSummaryResponse first = service.getEquipSummary(STUDENT, COURSE);
        EquipSummaryResponse second = service.getEquipSummary(STUDENT, COURSE);

        assertEquals(3, first.currentLives());
        assertEquals(2, second.currentLives());
        assertEquals(1, second.reservedLives());
    }

    // ---- no query ever writes ------------------------------------------------------------------

    @Test
    void queriesNeverLockOrInsertAnything() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenReturn(new InventoryHistoryPage(List.of(), 0));

        service.getInventory(STUDENT, COURSE);
        service.getItemHistory(STUDENT, COURSE, 0, 20);
        service.getEquipSummary(STUDENT, COURSE);

        verify(accountPort, never()).lockByKey(any(), any());
        verify(repository, never()).lockById(any());
        verify(repository, never()).lockByAccountId(any());
        verify(repository, never()).insert(any());
        verify(repository, never()).lockByAccountIdAndReservedChallengeIdAndStatus(any(), any(), any());
    }

    @Test
    void aBlankStudentOrCourseIsAnInvalidQuery() {
        actsAs("admin-1", InventoryRole.ADMIN);

        assertThrows(InvalidInventoryQueryException.class, () -> service.getInventory(" ", COURSE));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getInventory(STUDENT, null));
        verify(repository, never()).findViewsByAccountId(any());
        verify(repository, never()).findHistoryByAccountId(any(), anyInt(), anyInt());
    }

    @Test
    void anInvalidQueryNamesEveryMissingIdentifierAndThePagingLimits() {
        actsAs("admin-1", InventoryRole.ADMIN);

        assertEquals(List.of(FieldErrorDetail.of("studentId", FieldErrorCode.VALIDATION_REQUIRED),
                        FieldErrorDetail.of("courseId", FieldErrorCode.VALIDATION_REQUIRED)),
                assertThrows(InvalidInventoryQueryException.class,
                        () -> service.getInventory(" ", null)).getFieldErrors());
        assertEquals(List.of(FieldErrorDetail.outOfRange("size", 1, 100)),
                assertThrows(InvalidInventoryQueryException.class,
                        () -> service.getItemHistory(STUDENT, COURSE, 0, 101)).getFieldErrors());
    }

    @Test
    void theHistoryEntryOfAnUnconsumedItemHasNoConsumptionFields() {
        actsAs("admin-1", InventoryRole.ADMIN);
        accountExists(STUDENT, true);
        InventoryItemHistoryView idle = new InventoryItemHistoryView(UUID.randomUUID(), "Escudo", "SHIELD",
                ItemStatus.AVAILABLE, "ord-1", null, null, CREATED);
        when(repository.findHistoryByAccountId(ACCOUNT, 0, 20)).thenReturn(new InventoryHistoryPage(List.of(idle), 1));

        ItemHistoryEntryResponse entry = service.getItemHistory(STUDENT, COURSE, 0, 20).content().get(0);

        assertNull(entry.consumedChallengeId());
        assertNull(entry.consumedDatetime());
    }

    @Test
    void equipSummaryOfAMissingAccountIsNotFoundForEveryAllowedCaller() {
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        actsAs("caller", InventoryRole.MS);
        assertThrows(AccountNotFoundException.class, () -> service.getEquipSummary(STUDENT, COURSE));
        actsAs("admin-1", InventoryRole.ADMIN);
        assertThrows(AccountNotFoundException.class, () -> service.getEquipSummary(STUDENT, COURSE));
        actsAs(STUDENT, InventoryRole.ALUMNO);
        assertThrows(AccountNotFoundException.class, () -> service.getEquipSummary(STUDENT, COURSE));
        verify(repository, never()).findViewsByAccountId(any());
    }

    @Test
    void myInventoryOfAMissingAccountIsNotYetProvisioned() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        when(accountPort.findOptionalByKey(STUDENT, COURSE)).thenReturn(Optional.empty());

        // Same answer as GET /me: the enrollment event may not have created the account yet.
        assertThrows(AccountNotYetProvisionedException.class, () -> service.getMyInventory(COURSE));
    }

    @Test
    void aBlankOrMissingCourseIsRejectedInEveryQueryOnceAuthorized() {
        actsAs(STUDENT, InventoryRole.ALUMNO);
        assertThrows(InvalidInventoryQueryException.class, () -> service.getMyInventory(null));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getMyInventory(" "));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getEquipSummary(STUDENT, ""));

        actsAs("admin-1", InventoryRole.ADMIN);
        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(STUDENT, null, 0, 20));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(" ", COURSE, 0, 20));
        assertThrows(InvalidInventoryQueryException.class, () -> service.getItemHistory(null, COURSE, 0, 20));
        verify(accountPort, never()).findOptionalByKey(any(), any());
        verify(repository, never()).findHistoryByAccountId(any(), anyInt(), anyInt());
    }

    @Test
    void aCallerWithoutStaffPermissionIsDeniedBeforeCourseValidation() {
        actsAs("teacher-1", InventoryRole.PROFESOR);
        assertThrows(InventoryAccessDeniedException.class, () -> service.getEquipSummary(STUDENT, " "));
    }

    @Test
    void aCallerWithSeveralRolesGetsWhateverAnyOfThemAllows() {
        actsAs(STUDENT, InventoryRole.ALUMNO, InventoryRole.ADMIN);
        accountExists(OTHER_STUDENT, true, 2, 0);
        when(repository.findViewsByAccountId(ACCOUNT)).thenReturn(List.of());

        assertEquals(2, service.getEquipSummary(OTHER_STUDENT, COURSE).currentLives());
        assertTrue(service.getInventory(OTHER_STUDENT, COURSE).items().isEmpty());
        accountExists(STUDENT, true);
        assertTrue(service.getMyInventory(COURSE).items().isEmpty());
    }

    @Test
    void aStudentWhoIsAlsoATeacherStillOnlyGetsTheirOwnEquipSummary() {
        actsAs(STUDENT, InventoryRole.ALUMNO, InventoryRole.PROFESOR);

        assertThrows(InventoryAccessDeniedException.class, () -> service.getEquipSummary(OTHER_STUDENT, COURSE));
        verifyNoInteractions(accountPort, repository);
    }

    private void actsAs(String subjectId, InventoryRole... roles) {
        when(identityPort.currentActor()).thenReturn(Optional.of(new InventoryActor(subjectId, Set.of(roles))));
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader("X-Principal-Type", "user");
        request.addHeader("X-User-Id", UUID.randomUUID().toString());
        request.addHeader("X-Organization-Id", TestOrganizations.TEST_ORGANIZATION_ID);
        request.addHeader("X-User-Roles", java.util.Arrays.stream(roles)
                .map(Enum::name).collect(Collectors.joining(",")));
        RequestContextHolder.setRequestAttributes(new ServletRequestAttributes(request));
    }

    private void accountExists(String studentId, boolean active) {
        accountExists(studentId, active, 0, 0);
    }

    private void accountExists(String studentId, boolean active, int currentLives, int reservedLives) {
        accountExists(studentId, active, currentLives, reservedLives, BigDecimal.ZERO, BigDecimal.ZERO);
    }

    private void accountExists(String studentId, boolean active, int currentLives, int reservedLives,
                               BigDecimal totalBalance, BigDecimal reservedBalance) {
        when(accountPort.findOptionalByKey(studentId, COURSE)).thenReturn(Optional.of(
                new InventoryAccountHandleStub(ACCOUNT, studentId, COURSE, active, currentLives, reservedLives,
                        totalBalance, reservedBalance)));
    }

    private static InventoryItemView view(ItemStatus status) {
        return view(status, "cat-shield", "ABSORB_FAILURE", null, 2, 2);
    }

    private static InventoryItemView view(ItemStatus status, String catalogItemId, String itemEffect,
                                          ApplicableChallengeScope scope, int maxCharges, int remainingUses) {
        return new InventoryItemView(UUID.randomUUID(), "Escudo", "SHIELD", status, CREATED, catalogItemId,
                itemEffect, scope, maxCharges, remainingUses, null, null, null, null, null, true);
    }

    private static InventoryItemHistoryView historyView() {
        return new InventoryItemHistoryView(UUID.randomUUID(), "Escudo", "SHIELD", ItemStatus.CONSUMED,
                "ord-2305", "chl-450", Instant.parse("2026-09-19T20:22:05Z"), CREATED);
    }
}
