package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryView;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryPage;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerHistoryQuery;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.CoinsHistoryService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.data.domain.Page;
import org.springframework.stereotype.Service;

import java.util.UUID;

/**
 * History use case gated behind {@code app.coins.history.enabled} so the full
 * application boots without the real Persona 1 beans; the double is swapped in
 * the integration assembly (Entrega G). Isolation rule: the /me flavor always
 * derives the student from the verified identity, never from the URL.
 * Every administrative query of another student's history leaves one audit
 * line, written with AuditLogger once the page is read (G12-HU23a).
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.history.enabled", havingValue = "true", matchIfMissing = false)
public class CoinsHistoryServiceImpl implements CoinsHistoryService {

    /** Platform role that reads another student's history. */
    private static final String ADMIN = PlatformRoles.ADMIN;

    /** Verified identity source built from the gateway headers. */
    private final CoinsIdentityProvider identityProvider;
    /** Account identity mirror of person 1, used only to resolve the accountId. */
    private final CoinsAccountPort accountPort;
    /** Read boundary over the immutable coins ledger. */
    private final LedgerQueryService ledgerQueryService;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    public LedgerHistoryPage currentStudentHistory(String courseCohortId, LedgerHistoryQuery query) {
        ActorIdentity actor = identityProvider.currentActor();
        // Like GET /me: enrollment may not have created the account yet.
        UUID accountId = accountPort.findAccountIdByKey(actor.subjectId(), courseCohortId)
                .orElseThrow(AccountNotYetProvisionedException::new);
        LedgerHistoryPage page = pageFor(accountId, query);
        return new LedgerHistoryPage(page.content().stream().map(CoinsHistoryServiceImpl::forStudent).toList(),
                page.page(), page.size(), page.totalElements(), page.totalPages());
    }

    /**
     * A reversal reason is free text that may carry personal data: the student
     * sees the row without it (coins-reference.md, 2.2); a grant keeps its own (12).
     * @param entry one row of the page
     * @return the row, without the description when it is a reversal
     */
    private static LedgerEntryView forStudent(LedgerEntryView entry) {
        if (entry.movementType() != CoinMovementType.COINS_REVERSAL || entry.description() == null) {
            return entry;
        }
        return new LedgerEntryView(entry.id(), entry.amount(), entry.balanceAfter(), entry.movementType(),
                entry.sourceReferenceId(), null, entry.createdDatetime(), entry.reversionOfId(),
                entry.reversedByEntryId());
    }

    /** {@inheritDoc} */
    @Override
    public LedgerHistoryPage adminHistory(String studentId, String courseCohortId, LedgerHistoryQuery query) {
        ActorIdentity actor = identityProvider.currentActor();
        // P1 of docs/identity-adoption-plan.md: one permission covers the own and another
        // student's history, so the role still tells them apart until Identity answers.
        if (!actor.roles().contains(ADMIN)) {
            throw new HistoryAccessDeniedException("Another student's history is for an ADMIN");
        }
        UUID accountId = accountPort.findAccountIdByKey(studentId, courseCohortId).orElse(null);
        if (accountId == null) {
            // A mistyped studentId must not look like a student without movements.
            auditLogger.recordNow(historyQuery(actor, AuditResult.REJECTED, studentId, courseCohortId, query)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw new AccountNotFoundException(studentId, courseCohortId);
        }
        LedgerHistoryPage page = pageFor(accountId, query);
        // Audited once the page is read: the result, not the intention.
        auditLogger.record(historyQuery(actor, AuditResult.SUCCESS, studentId, courseCohortId, query)
                .accountId(accountId)
                .build());
        return page;
    }

    private static AuditEvent.Builder historyQuery(ActorIdentity actor, AuditResult result, String studentId,
                                                   String courseCohortId, LedgerHistoryQuery query) {
        return AuditEvent.of("COINS_HISTORY_QUERY", AuditActor.admin(actor.subjectId()), result)
                .detail("studentId", studentId)
                .detail("courseId", courseCohortId)
                .detail("page", query.page())
                .detail("size", query.size())
                .detail("from", query.from())
                .detail("to", query.to());
    }

    private LedgerHistoryPage pageFor(UUID accountId, LedgerHistoryQuery query) {
        return toHistoryPage(ledgerQueryService.getLedgerForAccount(accountId, query), query);
    }

    private LedgerHistoryPage toHistoryPage(Page<LedgerEntryView> page, LedgerHistoryQuery query) {
        return LedgerHistoryPage.of(page.getContent(), query, page.getTotalElements());
    }
}
