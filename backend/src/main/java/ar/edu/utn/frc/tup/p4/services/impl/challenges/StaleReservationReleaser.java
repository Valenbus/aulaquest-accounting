package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.lifeholds.LifeHoldEntity;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountInactiveException;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryAttemptLookup;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.audit.AuditActor;
import ar.edu.utn.frc.tup.p4.services.audit.AuditEvent;
import ar.edu.utn.frc.tup.p4.services.audit.AuditLogger;
import ar.edu.utn.frc.tup.p4.services.audit.AuditResult;
import ar.edu.utn.frc.tup.p4.services.impl.challenges.StaleReservationRule.Decision;
import ar.edu.utn.frc.tup.p4.services.inventory.InventoryItemService;
import ar.edu.utn.frc.tup.p4.services.lifeholds.LifeHoldTransactionService;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * Releases the reservation of one attempt once the engine confirmed it ended.
 * It runs inside the job's transaction for that attempt (READ_COMMITTED): it
 * locks the account first and checks again, under the lock, that there is
 * still something reserved. It is not a closure: it writes neither
 * challenge_settlements nor processed_events, and publishes no
 * LIQUIDATION_APPLIED.
 */
@Component
@RequiredArgsConstructor
@ConditionalOnProperty(name = "app.challenges.stale-reservations.enabled", havingValue = "true")
public class StaleReservationReleaser {

    /** Audit action of a released stale reservation. */
    static final String RELEASE_ACTION = "STALE_RESERVATION_RELEASED";

    /** Account access, for the account-first lock. */
    private final AccountAccessService accounts;
    /** Life holds of the account. */
    private final LifeHoldTransactionService lifeHolds;
    /** Releases the RESERVED items of an attempt. */
    private final InventoryItemService inventory;
    /** Reads the RESERVED items, to count them. */
    private final InventoryAttemptLookup items;
    /** Common audit writer. */
    private final AuditLogger auditLogger;

    /** What happened to the attempt. */
    public enum Outcome {
        /** Released. */
        RELEASED,
        /** Hold resolved or items released meanwhile, or the account is inactive. */
        NOTHING_TO_RELEASE
    }

    /**
     * Releases the hold (if PENDING) and the RESERVED items of the attempt.
     * @param accountId account of the attempt
     * @param challengeId id_attempt of the engine
     * @param why what made the release possible
     * @return whether it released something
     */
    public Outcome release(UUID accountId, String challengeId, Decision why) {
        // A candidate of any organization: its own is learned here (#590).
        StudentAccount account = OrganizationContext.withoutOrganization(() -> accounts.lockById(accountId));
        try (OrganizationContext.Scope ignored = OrganizationContext.open(account.getOrganizationId())) {
            try {
                account.requireActive();
            } catch (AccountInactiveException inactive) {
                // The deactivation already released everything.
                return Outcome.NOTHING_TO_RELEASE;
            }
            Optional<LifeHoldEntity> pending = lifeHolds.findLifeHold(accountId, challengeId)
                    .filter(LifeHoldEntity::isPending);
            int released;
            if (pending.isPresent()) {
                released = reservedItems(accountId, challengeId);
                lifeHolds.releaseForStaleReservation(accountId, challengeId);
            } else {
                released = inventory.releaseReservedItemsForChallenge(accountId, challengeId).size();
                if (released == 0) {
                    return Outcome.NOTHING_TO_RELEASE;
                }
            }
            auditLogger.record(AuditEvent.of(RELEASE_ACTION, AuditActor.system(), AuditResult.SUCCESS)
                    .accountId(accountId)
                    .reference(challengeId)
                    .reason(why == Decision.RELEASE_NOT_FOUND ? "not_found" : "closed")
                    .detail("hadHold", pending.isPresent())
                    .detail("items", released)
                    .build());
            return Outcome.RELEASED;
        }
    }

    private int reservedItems(UUID accountId, String challengeId) {
        return items.countReserved(accountId, challengeId);
    }
}
