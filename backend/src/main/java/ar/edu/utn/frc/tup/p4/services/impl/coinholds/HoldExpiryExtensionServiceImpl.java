package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.shared.OrganizationContext;
import ar.edu.utn.frc.tup.p4.entity.coinholds.CoinHoldEntity;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldOrderType;
import ar.edu.utn.frc.tup.p4.entity.coinholds.HoldStatus;
import ar.edu.utn.frc.tup.p4.exceptions.coinholds.InvalidHoldExpirationException;
import ar.edu.utn.frc.tup.p4.repositories.coinholds.CoinHoldRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldExpiryExtensionService;
import ar.edu.utn.frc.tup.p4.services.coinholds.HoldTtlSettings;
import ar.edu.utn.frc.tup.p4.shared.SystemActor;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Extension of the expiration of the holds of an order. No balance changes and no
 * ledger entry: it only moves expires_at of PENDING holds of an auction bid or a
 * collective goal, never past the TTL cap (#278).
 */
@Transactional(propagation = Propagation.MANDATORY)
public class HoldExpiryExtensionServiceImpl implements HoldExpiryExtensionService {

    /**
     * Order types whose expiration Market may move. A direct purchase is left out: its
     * TTL is decided by Accounting (t08.holds.direct_purchase_ttl_seconds) and the one
     * Market sends is ignored, so Market must not be able to stretch it either.
     */
    private static final Set<HoldOrderType> EXTENDABLE_TYPES =
            EnumSet.of(HoldOrderType.AUCTION_BID, HoldOrderType.COLLECTIVE_PURCHASE);

    /** Person 1's account access, for the account-first lock. */
    private final AccountAccessService accounts;
    /** coin_holds persistence. */
    private final CoinHoldRepository holds;
    /** The TTL cap (#278), the farthest an extension may reach. */
    private final HoldTtlSettings properties;
    /** UTC time source, the same one the hold service uses. */
    private final Clock clock;

    /**
     * Wires the collaborators.
     * @param accountAccess person 1's account access
     * @param holdRepository coin_holds persistence
     * @param holdsProperties lifetimes in force (t08.holds.* cache), with the TTL cap
     * @param time UTC time source
     */
    public HoldExpiryExtensionServiceImpl(AccountAccessService accountAccess, CoinHoldRepository holdRepository,
                                          HoldTtlSettings holdsProperties, Clock time) {
        this.accounts = Objects.requireNonNull(accountAccess, "accounts");
        this.holds = Objects.requireNonNull(holdRepository, "holds");
        this.properties = Objects.requireNonNull(holdsProperties, "properties");
        this.clock = Objects.requireNonNull(time, "clock");
    }

    /** {@inheritDoc} */
    @Override
    public List<CoinHoldEntity> extendExpiry(String courseId, String orderId, Instant requestedExpiresAt) {
        Objects.requireNonNull(courseId, "courseId");
        Objects.requireNonNull(orderId, "orderId");
        if (requestedExpiresAt == null) {
            throw new InvalidHoldExpirationException(null, "The new expiration is missing");
        }
        // expires_at is DATETIME(6): compare and store the value the row keeps, so a
        // repeated request with the same instant stays a no-op.
        Instant newExpiresAt = requestedExpiresAt.truncatedTo(ChronoUnit.MICROS);
        // The command runs in the organization of the order: its lifetimes apply.
        HoldTtlSettings ttl = properties.forOrganization(OrganizationContext.current().orElse(null));
        // Before locking, the largest cap: the order type is known once locked.
        requireWithinWindow(newExpiresAt, clock.instant(), largestCap(ttl));
        List<CoinHoldEntity> locked = lockPending(courseId, orderId);
        // Read again with every lock taken: a hold may expire while waiting for them.
        Instant now = clock.instant();
        List<CoinHoldEntity> extendable = new ArrayList<>();
        for (CoinHoldEntity hold : locked) {
            // A due hold belongs to the expiration job: it is not brought back.
            if (!hold.isExpiredAt(now)) {
                extendable.add(hold);
            }
        }
        // Each hold against the cap of its type: 16 days for an auction, 63 for
        // a collective goal (#310). One hold beyond its cap rejects the order.
        requireWithinWindow(newExpiresAt, now, largestCap(ttl));
        for (CoinHoldEntity hold : extendable) {
            requireWithinWindow(newExpiresAt, now, ttl.maxTtlSecondsFor(hold.getOrderType()));
        }
        // All checked before changing any: one shortening rejects the order.
        for (CoinHoldEntity hold : extendable) {
            if (newExpiresAt.isBefore(hold.getExpiresAt())) {
                throw new InvalidHoldExpirationException(newExpiresAt,
                        "An expiration extension cannot shorten a hold");
            }
        }
        for (CoinHoldEntity hold : extendable) {
            hold.extendExpiration(newExpiresAt, SystemActor.systemUserId());
        }
        extendable.sort(Comparator.comparing(CoinHoldEntity::getId));
        return extendable;
    }

    private static long largestCap(HoldTtlSettings ttl) {
        return Math.max(ttl.auctionMaxTtlSeconds(), ttl.collectiveMaxTtlSeconds());
    }

    // In the future, and no farther than the TTL cap from now.
    private void requireWithinWindow(Instant newExpiresAt, Instant now, long capSeconds) {
        if (!newExpiresAt.isAfter(now)) {
            throw new InvalidHoldExpirationException(newExpiresAt, "The new expiration must be in the future");
        }
        if (newExpiresAt.isAfter(now.plusSeconds(capSeconds))) {
            throw new InvalidHoldExpirationException(newExpiresAt, "The new expiration exceeds the TTL cap");
        }
    }

    // Locks each account once, in query order, then its hold, and keeps the
    // holds still PENDING. Direct purchases are skipped before locking: their
    // order type never changes.
    private List<CoinHoldEntity> lockPending(String courseId, String orderId) {
        List<CoinHoldEntity> locked = new ArrayList<>();
        Set<UUID> lockedAccounts = new HashSet<>();
        for (CoinHoldEntity unlocked : holds.findPendingByCourseOrder(courseId, orderId)) {
            if (!EXTENDABLE_TYPES.contains(unlocked.getOrderType())) {
                continue;
            }
            if (lockedAccounts.add(unlocked.getAccountId())) {
                accounts.lockById(unlocked.getAccountId());
            }
            holds.lockById(unlocked.getId())
                    .filter(hold -> hold.getStatus() == HoldStatus.PENDING)
                    .ifPresent(locked::add);
        }
        return locked;
    }
}
