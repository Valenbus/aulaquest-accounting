package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.authz.AuthzIdentity;
import ar.edu.utn.frc.tup.p4.authz.AuthzProperties;
import ar.edu.utn.frc.tup.p4.authz.PermissionDeniedException;
import ar.edu.utn.frc.tup.p4.authz.PermissionEvaluator;
import ar.edu.utn.frc.tup.p4.configs.AccountingPermissions;
import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorCode;
import ar.edu.utn.frc.tup.p4.dtos.FieldErrorDetail;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryItem;
import ar.edu.utn.frc.tup.p4.dtos.inventory.EquipSummaryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryItemResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.InventoryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemHistoryPageResponse;
import ar.edu.utn.frc.tup.p4.entity.inventory.ItemStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryHistoryPage;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemHistoryView;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemView;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryQueryService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Inventory queries. Authorization comes first in every method, before any
 * account or item is read. The account is found by student and cohort, so no
 * query ever mixes accounts of different courses; an inactive account is
 * still readable.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.queries.enabled", havingValue = "true", matchIfMissing = false)
public class InventoryQueryServiceImpl implements InventoryQueryService {

    /** Roles that stand in for the inventory permission while authz is off. */
    private static final String[] LEGACY_STAFF_INVENTORY_ROLES = {PlatformRoles.ADMIN};

    /** Inventory repository; only read methods are used here. */
    private final InventoryItemRepository itemRepository;
    /** Account mirror of person 1; read without lock. */
    private final InventoryAccountPort accountPort;
    /** Authenticated caller of the current request. */
    private final InventoryIdentityPort identityPort;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;
    /** Checks the administrator permission for another person's equipment summary. */
    private final PermissionEvaluator permissionEvaluator;
    /** Trusted Gateway header names used to build the current authorization identity. */
    private final AuthzProperties authzProperties;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public InventoryResponse getMyInventory(String courseId, List<String> statuses) {
        InventoryActor actor = requireActor();
        Set<ItemStatus> wanted = InventoryStatusFilter.parse(statuses);
        // Like GET /me: enrollment may not have created the account yet.
        return inventoryOf(findAccount(actor.subjectId(), courseId)
                .orElseThrow(AccountNotYetProvisionedException::new), wanted);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public InventoryResponse getInventory(String studentId, String courseId, List<String> statuses) {
        InventoryActor actor = requireActor();
        requireAdmin(actor);
        InventoryAccountHandle account;
        Set<ItemStatus> wanted;
        // A rejected query is audited at once: its exception rolls the transaction back.
        try {
            wanted = InventoryStatusFilter.parse(statuses);
            account = resolveAccount(studentId, courseId);
        } catch (InvalidInventoryQueryException invalid) {
            auditLogger.recordNow(itemsQuery(actor, AuditResult.REJECTED, studentId, courseId)
                    .reason("INVALID_QUERY").build());
            throw invalid;
        } catch (AccountNotFoundException missing) {
            auditLogger.recordNow(itemsQuery(actor, AuditResult.REJECTED, studentId, courseId)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw missing;
        }
        InventoryResponse response = inventoryOf(account, wanted);
        // Audited with the inventory already read; the line is written after the commit.
        auditLogger.record(itemsQuery(actor, AuditResult.SUCCESS, studentId, courseId)
                .accountId(account.getAccountId())
                .detail("items", response.items().size()).build());
        return response;
    }

    private static AuditEvent.Builder itemsQuery(InventoryActor actor, AuditResult result, String studentId,
                                                 String courseId) {
        return AuditEvent.of("ITEMS_QUERY", AuditActor.admin(actor.subjectId()), result)
                .detail("studentId", studentId)
                .detail("courseId", courseId);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public ItemHistoryPageResponse getItemHistory(String studentId, String courseId, int page, int size) {
        InventoryActor actor = requireActor();
        requireAdmin(actor);
        InventoryAccountHandle account;
        // A rejected query is audited at once: its exception rolls the transaction back.
        try {
            requirePage(page, size);
            account = resolveAccount(studentId, courseId);
        } catch (InvalidInventoryQueryException invalid) {
            auditLogger.recordNow(historyQuery(actor, AuditResult.REJECTED, studentId, courseId, page, size)
                    .reason("INVALID_QUERY").build());
            throw invalid;
        } catch (AccountNotFoundException missing) {
            auditLogger.recordNow(historyQuery(actor, AuditResult.REJECTED, studentId, courseId, page, size)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw missing;
        }
        InventoryHistoryPage history = itemRepository.findHistoryByAccountId(account.getAccountId(), page, size);
        List<ItemHistoryEntryResponse> content = history.content().stream()
                .map(InventoryQueryServiceImpl::toEntry).toList();
        int totalPages = (int) ((history.totalElements() + size - 1) / size);
        ItemHistoryPageResponse response =
                new ItemHistoryPageResponse(content, page, size, history.totalElements(), totalPages);
        // Audited with the page already read; the line is written after the commit.
        auditLogger.record(historyQuery(actor, AuditResult.SUCCESS, studentId, courseId, page, size)
                .accountId(account.getAccountId()).build());
        return response;
    }

    private static AuditEvent.Builder historyQuery(InventoryActor actor, AuditResult result, String studentId,
                                                   String courseId, int page, int size) {
        return AuditEvent.of("ITEMS_HISTORY_QUERY",
                        AuditActor.admin(actor.subjectId()), result)
                .detail("studentId", studentId)
                .detail("courseId", courseId)
                .detail("page", page)
                .detail("size", size);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public EquipSummaryResponse getEquipSummary(String studentId, String courseId) {
        // Authorize first: nothing of the account is read before this.
        InventoryActor actor = requireActor();
        requireEquipSummaryOwnershipOrService(actor, studentId);
        InventoryAccountHandle account = resolveAccount(studentId, courseId);
        // Time based items (tpi-accounting#447) are left out until PR B.
        // Roadmap rejects the whole summary if one item has no charges
        // (tpi-roadmap HttpInventoryClient: valid() needs max_charges and
        // remaining_uses). The inventory query still lists them.
        List<EquipSummaryItem> items = itemRepository.findViewsByAccountId(account.getAccountId()).stream()
                .filter(view -> view.maxCharges() != null)
                .map(InventoryQueryServiceImpl::toEquipItem)
                .toList();
        return new EquipSummaryResponse(account.getCurrentLives(), account.getReservedLives(),
                account.getAvailableBalance(), items);
    }

    private static EquipSummaryItem toEquipItem(InventoryItemView view) {
        return new EquipSummaryItem(view.itemInstanceId(), view.catalogItemId(), view.itemName(), view.itemType(),
                view.itemEffect(), view.applicableChallengeScope(), view.status(), view.maxCharges(),
                view.remainingUses(), view.equippedRow(), view.usableInExams());
    }

    private InventoryActor requireActor() {
        return identityPort.currentActor().orElseThrow(InventoryAccessDeniedException::new);
    }

    private void requireEquipSummaryOwnershipOrService(InventoryActor actor, String studentId) {
        boolean servicePrincipal = actor.hasRole(InventoryRole.MS);
        boolean ownAccount = actor.subjectId().equals(studentId);
        if (servicePrincipal || ownAccount) {
            return;
        }
        try {
            permissionEvaluator.require(AuthzIdentity.current(authzProperties.getHeaders()),
                    AccountingPermissions.INVENTORY_READ, LEGACY_STAFF_INVENTORY_ROLES);
        } catch (PermissionDeniedException denied) {
            throw new InventoryAccessDeniedException(denied);
        }
        requireAdmin(actor);
    }

    /**
     * P1 of docs/identity-adoption-plan.md: one permission covers the own and
     * another student's inventory, so the role still tells them apart until
     * Identity answers. With authz.mode=on the route's permission alone would
     * let a student read another student's inventory.
     * @param actor the authenticated caller
     */
    private static void requireAdmin(InventoryActor actor) {
        if (!actor.hasRole(InventoryRole.ADMIN)) {
            throw new InventoryAccessDeniedException();
        }
    }

    private static void requirePage(int page, int size) {
        if (page < 0) {
            throw new InvalidInventoryQueryException("Page cannot be negative",
                    List.of(FieldErrorDetail.outOfRange("page", 0, null)));
        }
        if (size < 1 || size > MAX_PAGE_SIZE) {
            throw new InvalidInventoryQueryException("Page size must be between 1 and " + MAX_PAGE_SIZE,
                    List.of(FieldErrorDetail.outOfRange("size", 1, MAX_PAGE_SIZE)));
        }
    }

    private InventoryAccountHandle resolveAccount(String studentId, String courseId) {
        return findAccount(studentId, courseId)
                .orElseThrow(() -> new AccountNotFoundException(studentId, courseId));
    }

    private Optional<InventoryAccountHandle> findAccount(String studentId, String courseId) {
        List<FieldErrorDetail> missing = new ArrayList<>();
        if (studentId == null || studentId.isBlank()) {
            missing.add(FieldErrorDetail.of("studentId", FieldErrorCode.VALIDATION_REQUIRED));
        }
        if (courseId == null || courseId.isBlank()) {
            missing.add(FieldErrorDetail.of("courseId", FieldErrorCode.VALIDATION_REQUIRED));
        }
        if (!missing.isEmpty()) {
            throw new InvalidInventoryQueryException("studentId and courseId are required", missing);
        }
        return accountPort.findOptionalByKey(studentId, courseId);
    }

    private InventoryResponse inventoryOf(InventoryAccountHandle account, Set<ItemStatus> statuses) {
        List<InventoryItemView> views = statuses.isEmpty()
                ? itemRepository.findViewsByAccountId(account.getAccountId())
                : itemRepository.findViewsByAccountId(account.getAccountId(), statuses);
        return new InventoryResponse(views.stream().map(InventoryQueryServiceImpl::toItem).toList());
    }

    private static InventoryItemResponse toItem(InventoryItemView view) {
        return new InventoryItemResponse(view.itemInstanceId(), view.catalogItemId(), view.itemName(),
                view.itemType(), view.itemEffect(), view.applicableChallengeScope(), view.status(),
                view.createdDatetime(), view.maxCharges(), view.remainingUses(), view.durationMinutes(),
                view.expiresAt(), view.equippedRow(), view.iconShape(), view.iconVariant(), view.usableInExams());
    }

    private static ItemHistoryEntryResponse toEntry(InventoryItemHistoryView view) {
        return new ItemHistoryEntryResponse(view.itemInstanceId(), view.itemName(), view.itemType(), view.status(),
                view.orderId(), view.consumedChallengeId(), view.consumedDatetime(), view.createdDatetime());
    }
}
