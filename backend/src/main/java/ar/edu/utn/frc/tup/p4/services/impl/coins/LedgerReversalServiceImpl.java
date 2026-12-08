package ar.edu.utn.frc.tup.p4.services.impl.coins;

import ar.edu.utn.frc.tup.p4.shared.ActorRole;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinMovementType;
import ar.edu.utn.frc.tup.p4.dtos.coins.LedgerEntryDraft;
import ar.edu.utn.frc.tup.p4.entity.coins.CoinsLedgerEntryEntity;
import ar.edu.utn.frc.tup.p4.exceptions.coins.DuplicateReversalException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ExpectedAmountMismatchException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.InvalidReversalReasonException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.LedgerEntryNotFoundException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalBlockedByPendingHoldsException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.ReversalOfReversalNotAllowedException;
import ar.edu.utn.frc.tup.p4.exceptions.coins.UnauthorizedReversalActorException;
import ar.edu.utn.frc.tup.p4.repositories.coins.CoinsLedgerRepository;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerReversalService;
import ar.edu.utn.frc.tup.p4.services.coins.LedgerWriteService;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountHandle;
import ar.edu.utn.frc.tup.p4.services.coins.ports.CoinsAccountPort;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Administrative coins reversal. Joins the caller's transaction and never
 * opens its own: the request handler owns it, with idempotency and response.
 * Concurrent reversals: account lock plus a locking duplicate check; the
 * unique constraint on reversion_of_id is only the last line of defense.
 */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.coins.writer.enabled", havingValue = "true", matchIfMissing = false)
// Every reversal path (direct, void, refund, attempt) shares the same checks
// and the same entry; split apart they would repeat them (#517).
@SuppressWarnings("PMD.GodClass")
public class LedgerReversalServiceImpl implements LedgerReversalService {

    /** Debits a purchase refund reverses: a direct purchase, a won auction. */
    private static final Set<CoinMovementType> PURCHASE_DEBITS = Set.of(CoinMovementType.DIRECT_PURCHASE_DEBIT,
            CoinMovementType.AUCTION_WIN_DEBIT);
    /** Entries the void of a manual grant reverses: nothing else, also for a professor. */
    private static final Set<CoinMovementType> MANUAL_GRANTS = Set.of(CoinMovementType.MANUAL_GRANT_CREDIT,
            CoinMovementType.MANUAL_GRANT_DEBIT);

    /** Append-only ledger: original lookup and duplicate checks. */
    private final CoinsLedgerRepository ledgerRepository;
    /** Account identity and locking mirror of person 1. */
    private final CoinsAccountPort accountPort;
    /** Ledger writer that records the COINS_REVERSAL entry and its event. */
    private final LedgerWriteService ledgerWriteService;
    /** Single writer of the accounting.audit line. */
    private final AuditLogger auditLogger;

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity reverseTransaction(UUID ledgerEntryId, UUID actorId, ActorRole actorRole,
                                                      String reason, BigDecimal expectedAmount) {
        requireAuthorizedActor(actorId, actorRole, false);
        return reverse(findOriginal(ledgerEntryId), actorId, actorRole, reason, expectedAmount);
    }

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity reverseManualGrant(UUID ledgerEntryId, UUID actorId, ActorRole actorRole,
                                                     String reason) {
        requireAuthorizedActor(actorId, actorRole, true);
        CoinsLedgerEntryEntity original = findOriginal(ledgerEntryId);
        if (!MANUAL_GRANTS.contains(original.getMovementType())) {
            // The void reads it as a grant of the cohort first: a bug. Checked here so the
            // professor this path admits never reverses any other entry (#520, COIN-06).
            throw new IllegalArgumentException("Only a manual grant is voided, not " + original.getMovementType());
        }
        return reverse(original, actorId, actorRole, reason, null);
    }

    /** {@inheritDoc} */
    @Override
    public CoinsLedgerEntryEntity reversePurchaseDebit(UUID ledgerEntryId, String producer, String reason) {
        CoinsLedgerEntryEntity original = ledgerRepository.findById(ledgerEntryId)
                .orElseThrow(() -> new LedgerEntryNotFoundException(ledgerEntryId));
        if (!PURCHASE_DEBITS.contains(original.getMovementType())) {
            // The refund rejects it first (HOLD_NOT_REFUNDABLE): a bug.
            throw new IllegalArgumentException("Only a purchase debit is refunded, not " + original.getMovementType());
        }
        CoinsAccountHandle account = accountPort.lockById(original.getAccountId());
        requireRefundableAccount(account);
        requireNotAlreadyReversed(original);
        requireNonBlankReason(reason);
        BigDecimal resultingBalance = account.getTotalBalance().add(original.getAmount().negate());
        // A refund only adds coins, so this guard can never fire; kept as a defense.
        requirePendingHoldsStayCovered(account, resultingBalance);
        UUID serviceActor = UUID.fromString(SystemActor.systemUserId());
        return postOne(original, account, resultingBalance, serviceActor, ActorRole.SERVICE, reason,
                AuditActor.service(producer));
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> findOrderEntries(UUID accountId, String orderId) {
        return ledgerRepository.findOrderEntries(accountId, orderId);
    }

    /** {@inheritDoc} */
    @Override
    public Optional<CoinsLedgerEntryEntity> findReversalOf(UUID originalId) {
        return ledgerRepository.findByReversionOfIdForUpdate(originalId);
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> findChallengeAcreditations(UUID accountId, String challengeId) {
        return ledgerRepository.findChallengeAcreditations(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    public boolean anyReversed(List<CoinsLedgerEntryEntity> entries) {
        return entries.stream()
                .anyMatch(entry -> ledgerRepository.findByReversionOfIdForUpdate(entry.getId()).isPresent());
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinsLedgerEntryEntity> reverseChallengeTransactions(List<UUID> ledgerEntryIds, UUID actorId,
                                                                     ActorRole actorRole, String reason) {
        requireAuthorizedActor(actorId, actorRole, true);
        List<CoinsLedgerEntryEntity> originals = ledgerEntryIds.stream()
                .map(id -> ledgerRepository.findById(id).orElseThrow(() -> new LedgerEntryNotFoundException(id)))
                .toList();
        if (originals.isEmpty() || originals.stream().map(CoinsLedgerEntryEntity::getAccountId).distinct()
                .count() != 1) {
            throw new IllegalArgumentException("The entries to reverse must belong to one account");
        }
        CoinsAccountHandle account = accountPort.lockById(originals.get(0).getAccountId());
        originals.forEach(original -> {
            requireReversiblePair(original, account);
            requireNotAlreadyReversed(original);
        });
        requireNonBlankReason(reason);
        BigDecimal net = originals.stream().map(CoinsLedgerEntryEntity::getAmount).reduce(BigDecimal.ZERO,
                BigDecimal::add).negate();
        // One guard for the whole net, before the first entry is written: all or nothing.
        requirePendingHoldsStayCovered(account, account.getTotalBalance().add(net));
        // One posting for the whole net: a step may pass below the reservations
        // if the next one brings the balance back (#552), so each entry is not
        // checked against them on its own (#517).
        List<LedgerEntryDraft> drafts = new ArrayList<>(originals.size());
        BigDecimal running = account.getTotalBalance();
        for (CoinsLedgerEntryEntity original : originals) {
            running = running.add(original.getAmount().negate());
            drafts.add(compensatingDraft(original, running, actorId, actorRole, reason));
        }
        List<CoinsLedgerEntryEntity> persisted = ledgerWriteService.postReversal(account, drafts);
        AuditActor auditActor = personOf(actorId, actorRole);
        for (int i = 0; i < originals.size(); i++) {
            audit(originals.get(i), drafts.get(i), auditActor);
        }
        return persisted;
    }

    private CoinsLedgerEntryEntity findOriginal(UUID ledgerEntryId) {
        return ledgerRepository.findById(ledgerEntryId)
                .orElseThrow(() -> new LedgerEntryNotFoundException(ledgerEntryId));
    }

    // The caller already checked the actor: the direct request only
    // trusts an ADMIN; the reversal of a settled attempt also trusts the
    // PROFESSOR that Motor reports, and the void of a manual grant the
    // professor who made it.
    private CoinsLedgerEntryEntity reverse(CoinsLedgerEntryEntity original, UUID actorId, ActorRole actorRole,
                                           String reason, BigDecimal expectedAmount) {
        CoinsAccountHandle account = accountPort.lockById(original.getAccountId());
        requireReversiblePair(original, account);
        requireNotAlreadyReversed(original);
        requireNonBlankReason(reason);
        requireMatchingExpectedAmount(original, expectedAmount);

        BigDecimal resultingBalance = account.getTotalBalance().add(original.getAmount().negate());
        // Pending holds must stay covered (agreed with Persona 4, PR #14).
        requirePendingHoldsStayCovered(account, resultingBalance);
        return postOne(original, account, resultingBalance, actorId, actorRole, reason,
                personOf(actorId, actorRole));
    }

    private static AuditActor personOf(UUID actorId, ActorRole actorRole) {
        return AuditActor.user(actorId.toString(), actorRole.name());
    }

    // Provisional rule (#435, PO point 4, team decision 2026-11-06): an
    // inactive account gets no refund. Relaxing it is this method only.
    private static void requireRefundableAccount(CoinsAccountHandle account) {
        account.requireActive();
    }

    // Posts the compensating entry of one original: LedgerWriteService.post
    // writes it and moves the balance, entry first (#517).
    private CoinsLedgerEntryEntity postOne(CoinsLedgerEntryEntity original, CoinsAccountHandle account,
                                           BigDecimal resultingBalance, UUID actorId, ActorRole actorRole,
                                           String reason, AuditActor auditActor) {
        LedgerEntryDraft draft = compensatingDraft(original, resultingBalance, actorId, actorRole, reason);
        CoinsLedgerEntryEntity persisted = ledgerWriteService.post(account, draft);
        audit(original, draft, auditActor);
        return persisted;
    }

    private static LedgerEntryDraft compensatingDraft(CoinsLedgerEntryEntity original, BigDecimal resultingBalance,
                                                      UUID actorId, ActorRole actorRole, String reason) {
        return new LedgerEntryDraft(UUID.randomUUID(), original.getAccountId(), original.getAmount().negate(),
                resultingBalance, CoinMovementType.COINS_REVERSAL, original.getSourceReferenceId(),
                original.getId(), actorId, actorRole, reason, actorId.toString(), null);
    }

    // Written after the caller's commit, so a rollback leaves no line. The
    // free-text reason is not audited: it may carry personal data, and the
    // ledger entry already stores it.
    private void audit(CoinsLedgerEntryEntity original, LedgerEntryDraft draft, AuditActor auditActor) {
        auditLogger.record(AuditEvent.of("COINS_REVERSAL", auditActor, AuditResult.SUCCESS)
                .accountId(original.getAccountId())
                .reference(original.getId())
                .detail("entryId", draft.ledgerEntryId())
                .detail("amount", draft.amount())
                .detail("balance", draft.balanceAfter())
                .build());
    }

    private void requireAuthorizedActor(UUID actorId, ActorRole actorRole, boolean professorAllowed) {
        if (actorId == null) {
            throw new UnauthorizedReversalActorException("A reversal requires an actor identifier");
        }
        boolean authorized = actorRole == ActorRole.ADMIN
                || professorAllowed && actorRole == ActorRole.PROFESSOR;
        if (!authorized) {
            throw new UnauthorizedReversalActorException(
                    "This coins ledger reversal is not allowed for the role: " + actorRole);
        }
    }

    private void requireReversiblePair(CoinsLedgerEntryEntity original, CoinsAccountHandle account) {
        if (original.getMovementType() == CoinMovementType.COINS_REVERSAL) {
            throw new ReversalOfReversalNotAllowedException(original.getId());
        }
        account.requireActive();
    }

    private void requireNotAlreadyReversed(CoinsLedgerEntryEntity original) {
        if (ledgerRepository.findByReversionOfIdForUpdate(original.getId()).isPresent()) {
            throw new DuplicateReversalException(original.getId());
        }
    }

    private void requireNonBlankReason(String reason) {
        if (reason == null || reason.isBlank()) {
            throw new InvalidReversalReasonException("A reversal requires a non-blank audit reason");
        }
        // Checked here so it becomes a business rejection (INVALID_REASON); the
        // entity's own check is a technical safety net that would end in the DLT.
        if (reason.length() > CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH) {
            throw new InvalidReversalReasonException("The audit reason exceeds "
                    + CoinsLedgerEntryEntity.DESCRIPTION_MAX_LENGTH + " characters");
        }
    }

    // Only a reversal that takes coins away can uncover a hold: one that adds
    // coins is never blocked, the same as the adjustment ("credits never
    // blocked", ChallengeAdjustmentServiceImpl), even on an under-reserved account.
    // The floor is the smaller of the reserved coins and the current balance, so
    // a result that does not go below the balance is never under it.
    private void requirePendingHoldsStayCovered(CoinsAccountHandle account, BigDecimal resultingBalance) {
        BigDecimal reserved = account.getReservedBalance();
        if (reserved.signum() > 0 && resultingBalance.compareTo(reserved.min(account.getTotalBalance())) < 0) {
            throw new ReversalBlockedByPendingHoldsException(account.getAccountId(), resultingBalance, reserved);
        }
    }

    private void requireMatchingExpectedAmount(CoinsLedgerEntryEntity original, BigDecimal expectedAmount) {
        if (expectedAmount == null) {
            return;
        }
        BigDecimal actualMagnitude = original.getAmount().abs();
        if (expectedAmount.compareTo(actualMagnitude) != 0) {
            throw new ExpectedAmountMismatchException(expectedAmount, actualMagnitude);
        }
    }
}
