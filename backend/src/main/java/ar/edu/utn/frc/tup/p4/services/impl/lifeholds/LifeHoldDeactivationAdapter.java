package ar.edu.utn.frc.tup.p4.services.impl.lifeholds;

import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldReleaseReason;
import ar.edu.utn.frc.tup.p4.repositories.lifeholds.LifeHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.PendingHoldsDeactivation;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountLifeReservationsPort;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import lombok.extern.slf4j.Slf4j;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Person 1's life reservations port: releases every PENDING life hold of an
 * account being deactivated. Person 1 already locked the account and saves it
 * afterwards; reserved items are returned by person 5's inventory deactivation.
 */
@Slf4j
public class LifeHoldDeactivationAdapter extends PendingHoldsDeactivation<LifeHoldEntity>
        implements AccountLifeReservationsPort {

    /** Audit action of the life holds released by a deactivation. */
    static final String RELEASED_BY_DEACTIVATION_ACTION = "LIFE_HOLDS_RELEASED_BY_DEACTIVATION";

    /** life_holds persistence. */
    private final LifeHoldRepository holds;
    /** Outbox writer of LIFE_HOLD_RELEASED. */
    private final LifeHoldEventWriter events;

    /**
     * Wires the collaborators.
     * @param holdRepository life_holds persistence
     * @param eventWriter outbox writer of the life hold events
     * @param time UTC time source
     * @param audit common audit writer
     */
    public LifeHoldDeactivationAdapter(LifeHoldRepository holdRepository, LifeHoldEventWriter eventWriter,
                                       Clock time, AuditLogger audit) {
        super(log, time, audit, RELEASED_BY_DEACTIVATION_ACTION, "life", "reservedLives");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.events = Objects.requireNonNull(eventWriter, "events");
    }

    @Override
    protected final List<LifeHoldEntity> lockPending(UUID accountId) {
        return holds.lockPendingByAccount(accountId);
    }

    @Override
    protected final void release(StudentAccount lockedAccount, LifeHoldEntity hold, Instant releasedAt) {
        ReservedLives.requireSingleLife(lockedAccount, hold);
        lockedAccount.releaseReservedLife();
        hold.release(LifeHoldReleaseReason.ACCOUNT_DEACTIVATED, SystemActor.systemUserId());
        events.released(hold, releasedAt);
    }

    @Override
    protected final Object reservedLeft(StudentAccount lockedAccount) {
        return lockedAccount.getReservedLives() == 0 ? null : lockedAccount.getReservedLives();
    }
}
