package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.InsufficientLivesException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldAlreadyExistsException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldInvalidStateException;
import ar.edu.utn.frc.tup.p4.exceptions.lifeholds.LifeHoldNotFoundException;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeResolution;
import ar.edu.utn.frc.tup.p4.services.lives.LivesLedgerWriteService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Life hold transitions over person 1's locked account.
 * Registered by LifeHoldsConfiguration only while app.lifeholds.enabled=true.
 */
@Slf4j
@Transactional(propagation = Propagation.MANDATORY)
@SuppressWarnings("PMD.CommentSize") // one @param per collaborator
public class LifeHoldTransactionServiceImpl implements LifeHoldTransactionService {

    /** Person 1: account lookup, pessimistic lock and flush of the locked row. */
    private final AccountAccessService accounts;
    /** life_holds persistence. */
    private final LifeHoldRepository holds;
    /** Person 5: returns the items reserved for a challenge whose hold ends unused. */
    private final InventoryItemService inventory;
    /** Outbox writer of the life hold events. */
    private final LifeHoldEventWriter events;
    /** Person 3: records the CHALLENGE_DEDUCT entry of a lost life. */
    private final LivesLedgerWriteService livesLedger;
    /** UTC time source for the release instants of the outbound events. */
    private final Clock clock;

    /**
     * Wires the collaborators.
     * @param accountAccess person 1's account access
     * @param holdRepository life_holds persistence
     * @param inventoryItems person 5's inventory
     * @param eventWriter outbox writer of the life hold events
     * @param livesLedgerWriter person 3's lives ledger writer
     * @param time UTC time source for the release instants of the outbound events
     */
    public LifeHoldTransactionServiceImpl(AccountAccessService accountAccess, LifeHoldRepository holdRepository,
                                          InventoryItemService inventoryItems, LifeHoldEventWriter eventWriter,
                                          LivesLedgerWriteService livesLedgerWriter, Clock time) {
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.inventory = Objects.requireNonNull(inventoryItems, "inventory");
        this.events = Objects.requireNonNull(eventWriter, "events");
        this.livesLedger = Objects.requireNonNull(livesLedgerWriter, "livesLedger");
        this.clock = Objects.requireNonNull(time, "clock");
    }

    /** {@inheritDoc} */
    @Override
    public LifeHoldEntity createLifeHold(StudentAccount lockedAccount, String challengeId) {
        StudentAccount account = Objects.requireNonNull(lockedAccount, "lockedAccount");
        account.requireActive();
        UUID accountId = account.getAccountId();
        // Safe without a hold lock: the account lock serializes every hold creation of
        // this account; the unique key is the last defense.
        if (holds.findByAccountAndChallenge(accountId, challengeId).isPresent()) {
            throw new LifeHoldAlreadyExistsException(accountId, challengeId);
        }
        return insertHold(account, challengeId);
    }

    private LifeHoldEntity insertHold(StudentAccount account, String challengeId) {
        AccountKey key = account.getKey();
        UUID accountId = account.getAccountId();
        int available = account.getCurrentLives() - account.getReservedLives();
        if (available < LifeHoldEntity.SINGLE_LIFE) {
            throw new InsufficientLivesException(accountId, available);
        }
        LifeHoldEntity hold = LifeHoldEntity.open(UUID.randomUUID(), accountId, key.studentId(),
                key.courseCohortId(), challengeId, SystemActor.systemUserId());
        holds.insert(hold);
        account.reserveLife();
        accounts.saveLocked(account);
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public Optional<LifeHoldEntity> findLifeHold(UUID accountId, String challengeId) {
        return holds.findByAccountAndChallenge(accountId, challengeId);
    }

    /** {@inheritDoc} */
    @Override
    public LifeHoldEntity releaseForChallengeCancellation(UUID accountId, String challengeId) {
        return releaseWithReason(accountId, challengeId, LifeHoldReleaseReason.CHALLENGE_ABORTED);
    }

    /** {@inheritDoc} */
    @Override
    public LifeHoldEntity releaseForStaleReservation(UUID accountId, String challengeId) {
        return releaseWithReason(accountId, challengeId, LifeHoldReleaseReason.STALE_RESERVATION);
    }

    private LifeHoldEntity releaseWithReason(UUID accountId, String challengeId, LifeHoldReleaseReason reason) {
        StudentAccount account = accounts.lockById(accountId);
        LifeHoldEntity hold = holds.lockByAccountAndChallenge(accountId, challengeId)
                .orElseThrow(() -> new LifeHoldNotFoundException(accountId, challengeId));
        releaseUnused(account, hold, reason);
        events.released(hold, clock.instant());
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public LifeHoldEntity resolveLifeHold(String eventId, UUID accountId, String challengeId,
                                          LifeResolution lifeResolution) {
        Objects.requireNonNull(lifeResolution, "lifeResolution");
        if (challengeId == null || challengeId.isBlank()) {
            throw new IllegalArgumentException("challengeId is required");
        }
        log.debug("Resolving life hold of account {} for challenge {} as {} (event {})", accountId, challengeId,
                lifeResolution, eventId);
        StudentAccount account = accounts.lockById(accountId);
        account.requireActive();
        LifeHoldEntity hold = holds.lockByAccountAndChallenge(accountId, challengeId)
                .orElseThrow(() -> new LifeHoldNotFoundException(accountId, challengeId));
        switch (lifeResolution) {
            case CHALLENGE_APPROVED -> releasePending(account, hold, LifeHoldReleaseReason.CHALLENGE_APPROVED);
            case SHIELD_APPLIED -> releasePending(account, hold, LifeHoldReleaseReason.SHIELD_APPLIED);
            case CHALLENGE_FAILED -> loseLife(account, hold);
            default -> throw new IllegalStateException("Unexpected life resolution: " + lifeResolution);
        }
        return hold;
    }

    /** {@inheritDoc} */
    @Override
    public int chargeLifeAfterStaleRelease(UUID accountId, String challengeId) {
        StudentAccount account = accounts.lockById(accountId);
        account.requireActive();
        LifeHoldEntity hold = holds.lockByAccountAndChallenge(accountId, challengeId)
                .orElseThrow(() -> new LifeHoldNotFoundException(accountId, challengeId));
        if (!hold.isReleasedAsStale()) {
            throw new LifeHoldInvalidStateException(hold.getId(), hold.getStatus());
        }
        // Decision of #588: a free life if there is one; otherwise zero, and the loss
        // still counts (the tie-break of the ranking), like a rectification at zero lives.
        int quantity = account.wouldUncoverReservedLives(1) ? 0 : -1;
        account.debitLives(-quantity);
        account.countLifeLost();
        accounts.saveLocked(account);
        livesLedger.recordLateChallengeDeduct(accountId, quantity, account.getCurrentLives(), challengeId,
                SystemActor.systemUserId());
        if (quantity == 0) {
            log.warn("Late closure of attempt {} on account {}: no free life to take ({} lives, {} reserved),"
                    + " the loss is counted with an entry of zero", challengeId, accountId,
                    account.getCurrentLives(), account.getReservedLives());
        }
        return quantity;
    }

    /**
     * Commits the hold and takes the reserved life for real: currentLives and
     * reservedLives one less, totalLivesLost one more, and the CHALLENGE_DEDUCT
     * entry. The account stops, as critical, when its lives left cannot cover
     * the reservations left: never clamped.
     * @param account locked account that owns the hold
     * @param hold locked hold
     */
    private void loseLife(StudentAccount account, LifeHoldEntity hold) {
        requirePending(hold);
        ReservedLives.requireSingleLife(account, hold);
        account.chargeReservedLife();
        hold.commit(SystemActor.systemUserId());
        accounts.saveLocked(account);
        livesLedger.recordChallengeDeduct(account.getAccountId(), account.getCurrentLives(), hold.getChallengeId(),
                SystemActor.systemUserId());
    }

    /**
     * Ends a PENDING hold whose life was not spent: RELEASED, its items back
     * to their row, in this order (account, hold, items).
     * @param account locked account that owns the hold
     * @param hold locked hold
     * @param reason why the hold is released
     */
    private void releaseUnused(StudentAccount account, LifeHoldEntity hold, LifeHoldReleaseReason reason) {
        releasePending(account, hold, reason);
        inventory.releaseReservedItemsForChallenge(account.getAccountId(), hold.getChallengeId());
    }

    /**
     * Releases a PENDING hold at no cost: RELEASED and one life less in
     * reservedLives. Leaves the reserved items untouched.
     * @param account locked account that owns the hold
     * @param hold locked hold
     * @param reason why the hold is released
     */
    private void releasePending(StudentAccount account, LifeHoldEntity hold, LifeHoldReleaseReason reason) {
        requirePending(hold);
        ReservedLives.requireSingleLife(account, hold);
        account.releaseReservedLife();
        hold.release(reason, SystemActor.systemUserId());
        accounts.saveLocked(account);
    }

    private static void requirePending(LifeHoldEntity hold) {
        if (!hold.isPending()) {
            throw new LifeHoldInvalidStateException(hold.getId(), hold.getStatus());
        }
    }
}
