package ar.edu.utn.frc.tup.p4.services.impl.challenges;

import ar.edu.utn.frc.tup.p4.services.impl.challenges.ChallengeReservationMetrics.Reason;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** accounting.challenges.reservations: name, tags and when each result is counted (G12-HU32 T19). */
class ChallengeReservationMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final ChallengeReservationMetrics metrics = new ChallengeReservationMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void nameAndTags() {
        metrics.created();

        assertEquals("accounting.challenges.reservations", ChallengeReservationMetrics.RESERVATIONS);
        Counter created = registry.get(ChallengeReservationMetrics.RESERVATIONS)
                .tag("result", "created").tag("reason", "none").counter();
        assertEquals(1, created.count());
        assertEquals(2, created.getId().getTags().size(), "only result and reason, never an id");
    }

    @Test
    void everySeriesExistsAtZeroFromTheStart() {
        Set<String> series = registry.get(ChallengeReservationMetrics.RESERVATIONS).counters().stream()
                .map(counter -> counter.getId().getTag("result") + "/" + counter.getId().getTag("reason"))
                .collect(Collectors.toSet());

        assertEquals(Set.of("created/none", "retried/none", "rejected/account_not_found",
                "rejected/account_inactive", "rejected/insufficient_lives", "rejected/challenge_already_resolved",
                "rejected/item_not_available", "rejected/reservation_in_progress", "rejected/invalid_request"),
                series);
        assertEquals(0, registry.get(ChallengeReservationMetrics.RESERVATIONS).counters().stream()
                .mapToDouble(Counter::count).sum());
    }

    @Test
    void aRejectionCountsWithTheReasonMotorReceives() {
        metrics.rejected(Reason.INSUFFICIENT_LIVES);

        assertEquals(1, count("rejected", "insufficient_lives"));
        assertEquals(0, count("rejected", "item_not_available"));
    }

    @Test
    void aRejectionCountsRightAwayEvenInsideATransaction() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.rejected(Reason.INSUFFICIENT_LIVES);

        assertEquals(1, count("rejected", "insufficient_lives"), "no wait for a commit");
        assertEquals(0, TransactionSynchronizationManager.getSynchronizations().size());
    }

    @Test
    void createdAndRetriedWaitForTheCommit() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.created();
        metrics.retried();

        assertEquals(0, count("created", "none"), "not before the commit");
        assertEquals(0, count("retried", "none"));
        TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

        assertEquals(1, count("created", "none"));
        assertEquals(1, count("retried", "none"));
    }

    @Test
    void aReservationRolledBackIsNotCounted() {
        TransactionSynchronizationManager.initSynchronization();
        metrics.created();

        TransactionSynchronizationManager.getSynchronizations()
                .forEach(sync -> sync.afterCompletion(TransactionSynchronization.STATUS_ROLLED_BACK));

        assertEquals(0, count("created", "none"));
    }

    private double count(String result, String reason) {
        return registry.get(ChallengeReservationMetrics.RESERVATIONS)
                .tag("result", result).tag("reason", reason).counter().count();
    }
}
