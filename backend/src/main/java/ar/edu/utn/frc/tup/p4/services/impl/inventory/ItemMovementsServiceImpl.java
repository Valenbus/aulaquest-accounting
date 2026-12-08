package ar.edu.utn.frc.tup.p4.services.impl.inventory;

import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementEntryResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsPageResponse;
import ar.edu.utn.frc.tup.p4.dtos.inventory.ItemMovementsQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InvalidInventoryQueryException;
import ar.edu.utn.frc.tup.p4.exceptions.inventory.InventoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.inventory.InventoryItemRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.inventory.ItemMovementsService;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountHandle;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryAccountPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryActor;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryIdentityPort;
import ar.edu.utn.frc.tup.p4.services.inventory.ports.InventoryRole;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Reads the item ledger. The account is found by student and cohort, so no
 * page mixes accounts of different courses; an inactive account is still
 * readable. Gated behind {@code app.inventory.queries.enabled}, like the
 * other inventory reads.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.inventory.queries.enabled", havingValue = "true", matchIfMissing = false)
public class ItemMovementsServiceImpl implements ItemMovementsService {

    /** Audit action of the ADMIN read. */
    private static final String ACTION = "ITEMS_MOVEMENTS_QUERY";

    /** Inventory repository; only read methods are used here. */
    private final InventoryItemRepository itemRepository;
    /** Account mirror of person 1; read without lock. */
    private final InventoryAccountPort accountPort;
    /** Authenticated caller of the current request. */
    private final InventoryIdentityPort identityPort;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public ItemMovementsPageResponse getMyItemMovements(String courseId, int page, int size, Instant from,
                                                        Instant to) {
        InventoryActor actor = requireActor();
        ItemMovementsQuery query = new ItemMovementsQuery(page, size, from, to);
        // Like GET /me: enrollment may not have created the account yet.
        InventoryAccountHandle account = accountPort.findOptionalByKey(actor.subjectId(), courseId)
                .orElseThrow(AccountNotYetProvisionedException::new);
        return pageOf(account, query);
    }

    /**
     * {@inheritDoc}
     */
    @Override
    @Transactional(readOnly = true)
    public ItemMovementsPageResponse getItemMovements(String studentId, String courseId, int page, int size,
                                                      Instant from, Instant to) {
        InventoryActor actor = requireActor();
        // P1 of docs/identity-adoption-plan.md: one permission covers the own and another
        // student's movements, so the role still tells them apart until Identity answers.
        if (!actor.hasRole(InventoryRole.ADMIN)) {
            throw new InventoryAccessDeniedException();
        }
        ItemMovementsQuery query;
        InventoryAccountHandle account;
        // A rejected query is audited at once: its exception rolls the transaction back.
        try {
            query = new ItemMovementsQuery(page, size, from, to);
            account = accountPort.findOptionalByKey(studentId, courseId)
                    .orElseThrow(() -> new AccountNotFoundException(studentId, courseId));
        } catch (InvalidInventoryQueryException invalid) {
            auditLogger.recordNow(audit(actor, AuditResult.REJECTED, studentId, courseId, page, size)
                    .reason("INVALID_QUERY").build());
            throw invalid;
        } catch (AccountNotFoundException missing) {
            auditLogger.recordNow(audit(actor, AuditResult.REJECTED, studentId, courseId, page, size)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw missing;
        }
        ItemMovementsPageResponse response = pageOf(account, query);
        // Audited with the page already read; the line is written after the commit.
        auditLogger.record(audit(actor, AuditResult.SUCCESS, studentId, courseId, page, size)
                .accountId(account.getAccountId()).build());
        return response;
    }

    private ItemMovementsPageResponse pageOf(InventoryAccountHandle account, ItemMovementsQuery query) {
        long total = itemRepository.countMovements(account.getAccountId(), query.from(), query.to());
        List<ItemMovementEntryResponse> content = (long) query.page() * query.size() >= total ? List.of()
                : itemRepository.findMovements(account.getAccountId(), query.from(), query.to(), query.page(),
                        query.size());
        return new ItemMovementsPageResponse(content, query.page(), query.size(), total,
                (int) ((total + query.size() - 1) / query.size()));
    }

    // @RequirePermission on the route checks the permission.
    private InventoryActor requireActor() {
        return identityPort.currentActor().orElseThrow(InventoryAccessDeniedException::new);
    }

    private static AuditEvent.Builder audit(InventoryActor actor, AuditResult result, String studentId,
                                            String courseId, int page, int size) {
        return AuditEvent.of(ACTION, AuditActor.admin(actor.subjectId()), result)
                .detail("studentId", studentId)
                .detail("courseId", courseId)
                .detail("page", page)
                .detail("size", size);
    }
}
