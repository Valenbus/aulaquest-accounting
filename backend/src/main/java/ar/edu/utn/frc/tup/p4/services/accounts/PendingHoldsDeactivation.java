package ar.edu.utn.frc.tup.p4.services.accounts;

import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import org.slf4j.Logger;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Releases every PENDING hold of one kind when an account is deactivated
 * (#517, PAT-03). The account is locked and saved by the caller.
 * @param <H> hold entity of the kind
 */
@Transactional(propagation = Propagation.MANDATORY)
public abstract class PendingHoldsDeactivation<H> {

    /** Logger of the concrete adapter, so each line names its kind. */
    private final Logger log;
    /** UTC time source for the release instant. */
    private final Clock clock;
    /** Line with the account and how many holds were released. */
    private final AuditLogger auditLogger;
    /** Audit action of this kind of hold. */
    private final String auditAction;
    /** Kind named in the log: coin, life. */
    private final String kind;
    /** Account field that must end at zero. */
    private final String counter;

    /**
     * @param logger logger of the concrete adapter
     * @param time UTC time source
     * @param audit common audit writer
     * @param action audit action of this kind of hold
     * @param holdKind kind named in the log
     * @param reservedCounter account field that must end at zero
     */
    protected PendingHoldsDeactivation(Logger logger, Clock time, AuditLogger audit, String action,
                                       String holdKind, String reservedCounter) {
        this.log = Objects.requireNonNull(logger, "logger");
        this.clock = Objects.requireNonNull(time, "clock");
        this.auditLogger = Objects.requireNonNull(audit, "auditLogger");
        this.auditAction = Objects.requireNonNull(action, "action");
        this.kind = Objects.requireNonNull(holdKind, "kind");
        this.counter = Objects.requireNonNull(reservedCounter, "counter");
    }

    /**
     * Releases the PENDING holds and checks nothing stays reserved.
     * @param lockedAccount account locked by the caller
     * @param context why and on whose behalf it is deactivated
     * @throws IllegalStateException when a reservation is left over
     */
    // Not final: the adapters are CGLIB proxies for @Transactional, and a final
    // method would run on the proxy, without its fields.
    public void releaseForDeactivation(StudentAccount lockedAccount, AccountDeactivationContext context) {
        Instant releasedAt = clock.instant();
        List<H> pending = lockPending(lockedAccount.getAccountId());
        for (H hold : pending) {
            release(lockedAccount, hold, releasedAt);
        }
        Object left = reservedLeft(lockedAccount);
        if (left != null) {
            log.error("CRITICAL: account {} keeps {} {} after releasing its {} PENDING {} holds",
                    lockedAccount.getAccountId(), counter, left, pending.size(), kind);
            throw new IllegalStateException(counter + " does not match the PENDING " + kind + " holds");
        }
        if (!pending.isEmpty()) {
            // record: written with the commit of the deactivation, never if it rolls back.
            auditLogger.record(AuditEvent.of(auditAction, actor(context), AuditResult.SUCCESS)
                    .accountId(lockedAccount.getAccountId())
                    .reference(context.eventId())
                    .detail("deletionReason", context.reason())
                    .detail("released", pending.size())
                    .build());
        }
    }

    /**
     * @param accountId account being deactivated
     * @return its PENDING holds, locked
     */
    protected abstract List<H> lockPending(UUID accountId);

    /**
     * Releases one hold: its reservation, its state and its event.
     * @param lockedAccount owner account
     * @param hold PENDING hold
     * @param releasedAt release instant
     */
    protected abstract void release(StudentAccount lockedAccount, H hold, Instant releasedAt);

    /**
     * @param lockedAccount account after every release
     * @return what it still reserves of this kind, or null when nothing
     */
    protected abstract Object reservedLeft(StudentAccount lockedAccount);

    // Courses asks for an unenrollment (its producer); the archive is a job (SYSTEM).
    private static AuditActor actor(AccountDeactivationContext context) {
        return context.producer() == null ? AuditActor.system() : AuditActor.service(context.producer());
    }
}
