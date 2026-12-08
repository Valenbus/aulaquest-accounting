package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.configs.PlatformRoles;
import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldView;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.ActiveCoinHoldsResponse;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldStatusResponse;
import ar.edu.utn.frc.tup.p4.dtos.coins.ActorIdentity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountNotYetProvisionedException;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.HoldNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.HistoryAccessDeniedException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldQueryService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsIdentityProvider;
import org.springframework.transaction.annotation.Transactional;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Reads coin holds without locking, in its own read-only transaction.
 * Built by CoinHoldQueryConfiguration. Like the coins history, the student
 * routes do not ask Courses: /me reads only the caller's own account. A missing
 * account is an error, never an empty list: an empty list means the account
 * exists and has no pending holds.
 */
public class CoinHoldQueryServiceImpl implements CoinHoldQueryService {

    /** Platform role that reads another student's holds. */
    private static final String ADMIN = PlatformRoles.ADMIN;

    /** coin_holds persistence. */
    private final CoinHoldRepository holds;
    /** Verified identity built from the gateway headers. */
    private final CoinsIdentityProvider identity;
    /** Account access, only to resolve the accountId of a student and cohort. */
    private final AccountAccessService accounts;
    /** Audit trail of administrative reads of another student's holds. */
    private final AuditLogger auditLogger;

    /**
     * Wires the collaborators.
     * @param holdRepository coin_holds persistence
     * @param identityProvider verified identity built from the gateway headers
     * @param accountAccess account access, to resolve the accountId
     * @param audit writer of the audit line
     */
    public CoinHoldQueryServiceImpl(CoinHoldRepository holdRepository, CoinsIdentityProvider identityProvider,
                                    AccountAccessService accountAccess, AuditLogger audit) {
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.identity = Objects.requireNonNull(identityProvider, "identity");
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public CoinHoldStatusResponse getHold(UUID holdId) {
        // A hold of an account of another organization answers exactly like a missing one:
        // the account lookup only sees the current organization. One read, by the student
        // and cohort the hold keeps; never findById + catch, whose transactional proxy
        // would mark this read-only transaction rollback-only.
        return holds.findById(holdId)
                .flatMap(hold -> accounts.findOptionalByKey(new AccountKey(hold.getStudentId(), hold.getCourseId()))
                        .filter(account -> hold.getAccountId().equals(account.getAccountId()))
                        .map(account -> toResponse(hold, account.getOrganizationId())))
                .orElseThrow(() -> new HoldNotFoundException(holdId));
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public CoinHoldStatusResponse getHoldByOrder(String studentId, String courseCohortId, String orderId) {
        // UNIQUE(account_id, order_id): an order has at most one hold per account. The
        // account lookup only sees the current organization, so another one's is a miss.
        return accounts.findOptionalByKey(new AccountKey(studentId, courseCohortId))
                .flatMap(account -> holds.findByAccountAndOrder(account.getAccountId(), orderId)
                        .map(hold -> toResponse(hold, account.getOrganizationId())))
                .orElseThrow(HoldNotFoundException::forOrder);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public ActiveCoinHoldsResponse getMyActiveHolds(String courseCohortId) {
        // Like GET /me: enrollment may not have created the account yet.
        UUID accountId = accountIdOf(identity.currentActor().subjectId(), courseCohortId)
                .orElseThrow(AccountNotYetProvisionedException::new);
        return activeHoldsOf(accountId);
    }

    /** {@inheritDoc} */
    @Override
    @Transactional(readOnly = true)
    public ActiveCoinHoldsResponse getActiveHolds(String studentId, String courseCohortId) {
        ActorIdentity actor = identity.currentActor();
        // P1 of docs/identity-adoption-plan.md: one permission covers the own and another
        // student's holds, so the role still tells them apart until Identity answers.
        if (!actor.roles().contains(ADMIN)) {
            throw new HistoryAccessDeniedException("Another student's holds are for an ADMIN");
        }
        String adminId = actor.subjectId();
        UUID accountId = accountIdOf(studentId, courseCohortId).orElse(null);
        if (accountId == null) {
            // A mistyped studentId must not look like a student without holds. Audited
            // at once: the exception rolls the transaction back.
            auditLogger.recordNow(holdsQuery(adminId, AuditResult.REJECTED, studentId, courseCohortId)
                    .reason("ACCOUNT_NOT_FOUND").build());
            throw new AccountNotFoundException(studentId, courseCohortId);
        }
        ActiveCoinHoldsResponse response = activeHoldsOf(accountId);
        // Audited with the holds read: the result, not the intention.
        auditLogger.record(holdsQuery(adminId, AuditResult.SUCCESS, studentId, courseCohortId)
                .accountId(accountId)
                .detail("activeHolds", response.activeHolds().size())
                .build());
        return response;
    }

    private static AuditEvent.Builder holdsQuery(String adminId, AuditResult result, String studentId,
                                                 String courseCohortId) {
        return AuditEvent.of("COIN_HOLDS_QUERY", AuditActor.admin(adminId), result)
                .detail("studentId", studentId)
                .detail("courseId", courseCohortId);
    }

    private Optional<UUID> accountIdOf(String studentId, String courseCohortId) {
        return accounts.findOptionalByKey(new AccountKey(studentId, courseCohortId))
                .map(account -> account.getAccountId());
    }

    private ActiveCoinHoldsResponse activeHoldsOf(UUID accountId) {
        return new ActiveCoinHoldsResponse(holds.findPendingByAccount(accountId)
                .stream().map(CoinHoldQueryServiceImpl::toView).toList());
    }

    private static CoinHoldStatusResponse toResponse(CoinHoldEntity hold, String organizationId) {
        return new CoinHoldStatusResponse(hold.getId(), hold.getOrderId(), hold.getOrderType(), hold.getAmount(),
                hold.getStatus(), hold.getExpiresAt(), hold.getReleaseReason(), organizationId,
                hold.getStudentId(), hold.getCourseId(), hold.getOfferId(), hold.getCreditsQuantity());
    }

    private static ActiveCoinHoldView toView(CoinHoldEntity hold) {
        return new ActiveCoinHoldView(hold.getId(), hold.getOrderId(), hold.getOrderType(), hold.getAmount(),
                hold.getExpiresAt());
    }
}
