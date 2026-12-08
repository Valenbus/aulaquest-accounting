package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Locale;

/**
 * How each challenge reservation of Motor ended, exposed at
 * /actuator/prometheus. Name accounting.challenges.reservations and
 * low-cardinality tags (docs/observability/metrics.md): never an account,
 * student or attempt id. Motor turns every rejection into a 503 without
 * reading the reason, so this is where the reason can be seen.
 */
@Slf4j
@Component
public class ChallengeReservationMetrics {

    /** Reservations by result and reason. */
    public static final String RESERVATIONS = "accounting.challenges.reservations";

    /** Reason tag of a reservation that was not rejected. */
    static final String NO_REASON = "none";

    /** How one reservation ended. */
    public enum Result {
        /** A new reservation: the life hold (if a life is at stake) and the items. */
        CREATED,
        /** Motor resumed an attempt whose hold is still PENDING: same answer again. */
        RETRIED,
        /** Refused with a reason of the contract with Motor. */
        REJECTED
    }

    /** Reason of a rejected reservation, as Motor receives it. */
    public enum Reason {
        /** The account does not exist. */
        ACCOUNT_NOT_FOUND,
        /** The account is inactive. */
        ACCOUNT_INACTIVE,
        /** No life left to reserve. */
        INSUFFICIENT_LIVES,
        /** The attempt already has a hold that is no longer PENDING. */
        CHALLENGE_ALREADY_RESOLVED,
        /** An equipped item stopped being available. */
        ITEM_NOT_AVAILABLE,
        /** Two requests for the same attempt at once. */
        RESERVATION_IN_PROGRESS,
        /** The body could not be read or did not pass validation. */
        INVALID_REQUEST
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every known series at 0: without it increase() misses the
     * first reservation of each pod (from "missing" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public ChallengeReservationMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        counter(Result.CREATED, NO_REASON);
        counter(Result.RETRIED, NO_REASON);
        for (Reason reason : Reason.values()) {
            counter(Result.REJECTED, tag(reason));
        }
    }

    /** Counts a new reservation once its transaction commits. */
    void created() {
        afterCommit(Result.CREATED, NO_REASON);
    }

    /** Counts a resumed reservation once its transaction commits. */
    void retried() {
        afterCommit(Result.RETRIED, NO_REASON);
    }

    /**
     * Counts a rejected reservation right away: the handler runs after the
     * rollback, the answer to Motor is already decided and nothing is retried.
     * @param reason reason sent to Motor
     */
    public void rejected(Reason reason) {
        count(Result.REJECTED, tag(reason));
    }

    private void afterCommit(Result result, String reason) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            count(result, reason);
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                // The commit already happened: a failure to count must not fail the reservation.
                count(result, reason);
            }
        });
    }

    private void count(Result result, String reason) {
        try {
            counter(result, reason).increment();
        } catch (RuntimeException e) {
            log.warn("Could not count {} {}", RESERVATIONS, result, e);
        }
    }

    private Counter counter(Result result, String reason) {
        return Counter.builder(RESERVATIONS)
                .description("Challenge reservations of Motor by result and reason")
                .tag("result", tag(result))
                .tag("reason", reason)
                .register(registry);
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
