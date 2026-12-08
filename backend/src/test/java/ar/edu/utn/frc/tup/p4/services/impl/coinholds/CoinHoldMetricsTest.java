package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext.Transport;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Names and tags of the coin hold metrics: they are the contract with Grafana. */
class CoinHoldMetricsTest {

    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private final CoinHoldMetrics metrics = new CoinHoldMetrics(registry);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    @Test
    void namesFollowTheConvention() {
        assertEquals("accounting.holds.commands", CoinHoldMetrics.COMMANDS);
        assertEquals("accounting.holds.expiration.runs", CoinHoldMetrics.EXPIRATION_RUNS);
        assertEquals("accounting.holds.expiration.holds", CoinHoldMetrics.EXPIRATION_HOLDS);
    }

    @Test
    void everyKnownSeriesStartsAtZero() {
        int commands = CoinHoldCommandType.values().length;
        int reasons = HoldRejectionReason.values().length;
        int transports = Transport.values().length;
        assertEquals(commands * transports * (3 + reasons), registry.get(CoinHoldMetrics.COMMANDS).counters().size());
        assertEquals(2, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).counters().size());
        assertEquals(3, registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).counters().size());
        assertEquals(0, registry.get(CoinHoldMetrics.COMMANDS).counters().stream()
                .mapToDouble(Counter::count).sum());
    }

    @Test
    void anAppliedCommandWithoutTransactionCountsRightAway() {
        metrics.applied(kafka(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED));

        assertEquals(1, command("confirm", "applied", "none").count());
        assertEquals(Set.of("command", "transport", "result", "reason"),
                tagKeys(command("confirm", "applied", "none")));
    }

    @Test
    void anHttpCommandIsCountedApartFromKafka() {
        metrics.applied(new HoldCommandContext("e1", CoinHoldCommandType.HOLD_CREATE_REQUESTED, "p",
                Transport.HTTP));

        assertEquals(0, command("create", "applied", "none").count());
        assertEquals(1, registry.get(CoinHoldMetrics.COMMANDS).tag("command", "create").tag("transport", "http")
                .tag("result", "applied").tag("reason", "none").counter().count());
    }

    private static HoldCommandContext kafka(CoinHoldCommandType type) {
        return new HoldCommandContext("e1", type, "p");
    }

    @Test
    void anAppliedCommandWaitsForTheCommit() {
        openTransaction();

        metrics.applied(kafka(CoinHoldCommandType.HOLD_CREATE_REQUESTED));
        assertEquals(0, command("create", "applied", "none").count(), "nothing before the commit");

        commit();
        assertEquals(1, command("create", "applied", "none").count());
    }

    @Test
    void aRolledBackCommandIsNeverCounted() {
        openTransaction();

        metrics.applied(kafka(CoinHoldCommandType.HOLD_CREATE_REQUESTED));
        TransactionSynchronizationManager.clearSynchronization();

        assertEquals(0, command("create", "applied", "none").count());
    }

    @Test
    void synchronizationWithoutARealTransactionCountsRightAway() {
        TransactionSynchronizationManager.initSynchronization();

        metrics.applied(kafka(CoinHoldCommandType.HOLD_CREATE_REQUESTED));

        assertEquals(1, command("create", "applied", "none").count(), "nothing would ever commit it");
    }

    @Test
    void aRejectionCarriesItsReasonInLowerCase() {
        metrics.rejected(kafka(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED), HoldRejectionReason.INSUFFICIENT_BALANCE);

        assertEquals(1, command("confirm", "rejected", "insufficient_balance").count());
    }

    @Test
    void aRejectionWaitsForTheCommitOfItsOwnTransaction() {
        openTransaction();

        metrics.rejected(kafka(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED), HoldRejectionReason.INVALID_HOLD_STATE);
        assertEquals(0, command("confirm", "rejected", "invalid_hold_state").count(), "nothing before the commit");

        commit();
        assertEquals(1, command("confirm", "rejected", "invalid_hold_state").count());
    }

    @Test
    void aRolledBackRejectionIsNeverCounted() {
        openTransaction();

        metrics.rejected(kafka(CoinHoldCommandType.HOLD_CONFIRM_REQUESTED), HoldRejectionReason.INVALID_HOLD_STATE);
        TransactionSynchronizationManager.clearSynchronization();

        assertEquals(0, command("confirm", "rejected", "invalid_hold_state").count());
    }

    @Test
    void aRedeliveryIsADuplicateWithoutReason() {
        metrics.duplicate(kafka(CoinHoldCommandType.HOLD_RELEASE_REQUESTED));

        assertEquals(1, command("release", "duplicate", "none").count());
    }

    @Test
    void aReusedRequestIdIsAConflictWithoutReasonAndNotADuplicate() {
        metrics.conflict(new HoldCommandContext(UUID.randomUUID().toString(),
                CoinHoldCommandType.HOLD_CREATE_REQUESTED, "market-service", HoldCommandContext.Transport.HTTP));

        assertEquals(1, registry.get(CoinHoldMetrics.COMMANDS).tag("command", "create").tag("transport", "http")
                .tag("result", "conflict").tag("reason", "none").counter().count());
        assertEquals(0, registry.get(CoinHoldMetrics.COMMANDS).tag("command", "create").tag("transport", "http")
                .tag("result", "duplicate").counter().count());
    }

    @Test
    void aRunCountsEachListedHoldByHowItEnded() {
        metrics.runCompleted(new CoinHoldExpirationRun(5, 3, 1));

        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "completed").counter().count());
        assertEquals(3, hold("expired").count());
        assertEquals(1, hold("failed").count());
        assertEquals(1, hold("skipped").count(), "listed but resolved by a confirm or release first");
    }

    @Test
    void anEmptyRunCountsOnlyTheRun() {
        metrics.runCompleted(new CoinHoldExpirationRun(0, 0, 0));

        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "completed").counter().count());
        assertEquals(0, registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).counters().stream()
                .mapToDouble(Counter::count).sum());
    }

    @Test
    void aFailedRunIsCounted() {
        metrics.runFailed();

        assertEquals(1, registry.get(CoinHoldMetrics.EXPIRATION_RUNS).tag("result", "failed").counter().count());
    }

    private Counter command(String command, String result, String reason) {
        return registry.get(CoinHoldMetrics.COMMANDS)
                .tag("command", command).tag("transport", "kafka").tag("result", result).tag("reason", reason)
                .counter();
    }

    private Counter hold(String result) {
        return registry.get(CoinHoldMetrics.EXPIRATION_HOLDS).tag("result", result).counter();
    }

    private static Set<String> tagKeys(Counter counter) {
        return counter.getId().getTags().stream().map(Tag::getKey).collect(Collectors.toSet());
    }

    private static void openTransaction() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    private static void commit() {
        List<TransactionSynchronization> synchronizations = TransactionSynchronizationManager.getSynchronizations();
        TransactionSynchronizationManager.clearSynchronization();
        synchronizations.forEach(TransactionSynchronization::afterCommit);
    }
}
