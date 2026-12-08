package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationService;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Releases a coin hold whose TTL passed. Runs inside the job's per-hold
 * transaction. Nothing is written to the ledger: a release never debits.
 */
public class CoinHoldExpirationServiceImpl implements CoinHoldExpirationService {

    /** Audit action of a hold released because its TTL passed. */
    static final String EXPIRE_ACTION = "HOLD_EXPIRE";

    /** Person 1's account access, for the account-first lock. */
    private final AccountAccessService accounts;
    /** coin_holds persistence. */
    private final CoinHoldRepository holds;
    /** Outbox writer of HOLD_EXPIRED. */
    private final CoinHoldEventWriter events;
    /** UTC time source of the expiration instant. */
    private final Clock clock;
    /** Line with the expired hold, its account and the coins it gave back. */
    private final AuditLogger auditLogger;

    /**
     * Wires the collaborators.
     * @param accountAccess person 1's account access
     * @param holdRepository coin_holds persistence
     * @param eventWriter outbox writer of the coin hold events
     * @param time UTC time source
     * @param audit common audit writer
     */
    public CoinHoldExpirationServiceImpl(AccountAccessService accountAccess, CoinHoldRepository holdRepository,
                                         CoinHoldEventWriter eventWriter, Clock time, AuditLogger audit) {
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.events = Objects.requireNonNull(eventWriter, "events");
        this.clock = Objects.requireNonNull(time, "clock");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
    }

    /** {@inheritDoc} */
    @Override
    public boolean expireHold(UUID holdId) {
        // Read without a lock only to learn the account, which is always
        // locked first.
        Optional<CoinHoldEntity> unlocked = holds.findById(holdId);
        if (unlocked.isEmpty()) {
            return false;
        }
        // A hold of any organization: its own is learned here (#590).
        StudentAccount account = OrganizationContext.withoutOrganization(
                () -> accounts.lockById(unlocked.get().getAccountId()));
        // The job lists holds of every organization: each one is released
        // in the organization of its account.
        try (OrganizationContext.Scope ignored = OrganizationContext.open(account.getOrganizationId())) {
            return expireLocked(holdId, account);
        }
    }

    private boolean expireLocked(UUID holdId, StudentAccount account) {
        Instant now = clock.instant();
        Optional<CoinHoldEntity> locked = holds.lockById(holdId);
        // A confirm or release may have won the lock since the batch was
        // listed.
        if (locked.isEmpty() || !locked.get().isExpiredAt(now)) {
            return false;
        }
        CoinHoldEntity hold = locked.get();
        CoinHoldReserves.release(account, hold);
        hold.release(HoldReleaseReason.TTL_EXPIRED, SystemActor.systemUserId());
        accounts.saveLocked(account);
        events.expired(hold, now);
        // record: sent with this hold's commit, never if it rolls back.
        auditLogger.record(AuditEvent.of(EXPIRE_ACTION, AuditActor.system(), AuditResult.SUCCESS)
                .accountId(account.getAccountId())
                .reference(hold.getId())
                .reason(HoldReleaseReason.TTL_EXPIRED.name())
                .detail("orderId", hold.getOrderId())
                .detail("orderType", hold.getOrderType())
                .detail("amount", hold.getAmount())
                .build());
        return true;
    }
}
