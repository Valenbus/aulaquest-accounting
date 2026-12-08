package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.PendingHoldsDeactivation;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountCoinReservationsPort;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Person 1's coin reservations port: releases every PENDING coin hold of an
 * account being deactivated. Person 1 already locked the account and saves it
 * afterwards. Nothing is written to the ledger: a release never debits.
 */
@Slf4j
public class CoinHoldDeactivationAdapter extends PendingHoldsDeactivation<CoinHoldEntity>
        implements AccountCoinReservationsPort {

    /** Audit action of the coin holds released by a deactivation. */
    static final String RELEASED_BY_DEACTIVATION_ACTION = "HOLDS_RELEASED_BY_DEACTIVATION";

    /** coin_holds persistence. */
    private final CoinHoldRepository holds;
    /** Outbox writer of HOLD_RELEASED. */
    private final CoinHoldEventWriter events;

    /**
     * Wires the collaborators.
     * @param holdRepository coin_holds persistence
     * @param eventWriter outbox writer of the coin hold events
     * @param time UTC time source
     * @param audit common audit writer
     */
    public CoinHoldDeactivationAdapter(CoinHoldRepository holdRepository, CoinHoldEventWriter eventWriter,
                                       Clock time, AuditLogger audit) {
        super(log, time, audit, RELEASED_BY_DEACTIVATION_ACTION, "coin", "reservedBalance");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.events = Objects.requireNonNull(eventWriter, "events");
    }

    @Override
    protected final List<CoinHoldEntity> lockPending(UUID accountId) {
        return holds.lockPendingByAccount(accountId);
    }

    @Override
    protected final void release(StudentAccount lockedAccount, CoinHoldEntity hold, Instant releasedAt) {
        CoinHoldReserves.release(lockedAccount, hold);
        hold.release(HoldReleaseReason.ACCOUNT_DEACTIVATED, SystemActor.systemUserId());
        events.released(hold, releasedAt);
    }

    @Override
    protected final Object reservedLeft(StudentAccount lockedAccount) {
        return lockedAccount.getReservedBalance().signum() == 0 ? null : lockedAccount.getReservedBalance();
    }
}
