package ar.edu.utn.frc.tup.p4.services.impl.coinholds;

import ar.edu.utn.frc.tup.p4.dtos.coinholds.CoinHoldCommandType;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldCommandContext.Transport;
import ar.edu.utn.frc.tup.p4.dtos.coinholds.HoldRejectionReason;
import ar.edu.utn.frc.tup.p4.services.coinholds.CoinHoldExpirationRun;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Locale;

/**
 * Coin hold metrics, exposed at /actuator/prometheus: Market's commands and the
 * TTL expiration job. Names accounting.holds.* and low-cardinality tags
 * (docs/observability/metrics.md): never an account, student, hold or order id.
 */
@Slf4j
@Component
public class CoinHoldMetrics {

    /** Market's hold commands by command, result and reason. */
    public static final String COMMANDS = "accounting.holds.commands";

    /** Runs of the expiration job by result. */
    public static final String EXPIRATION_RUNS = "accounting.holds.expiration.runs";

    /** Holds the expiration job listed, by how each one ended. */
    public static final String EXPIRATION_HOLDS = "accounting.holds.expiration.holds";

    /** Reads of the t08.holds.* values of an organization by result (JOB-01). */
    public static final String PARAMETERS_REFRESH = "accounting.holds.parameters.refresh";

    /** Reason tag of a command that was not rejected. */
    static final String NO_REASON = "none";

    /** Tag of the result of every series. */
    private static final String RESULT_TAG = "result";

    /** How one hold command ended. */
    public enum CommandResult {
        /** The transition was applied and its reply committed. */
        APPLIED,
        /** Answered HOLD_REJECTED with a reason of the contract with Market. */
        REJECTED,
        /** A redelivery: the saved reply was resent, nothing was applied again. */
        DUPLICATE,
        /** HTTP only: the request_id was already used by another request, answered 409. */
        CONFLICT
    }

    /** How one run of the expiration job ended. */
    public enum RunResult {
        /** It went through its whole batch, even if some holds failed. */
        COMPLETED,
        /** It stopped with an exception before going through the batch. */
        FAILED
    }

    /** How the read of the t08.holds.* values of one organization ended. */
    public enum ParametersResult {
        /** Every key was read, with or without a usable value. */
        READ,
        /** That organization failed (for example, its token); the others are still read. */
        FAILED,
        /** Backoffice or the Gateway was down for everyone: the run stopped. */
        UNAVAILABLE,
        /** The startup load ran out of time before this organization (SCALE-07). */
        DEFERRED
    }

    /** How one listed hold ended in the expiration job. */
    public enum HoldResult {
        /** Released with TTL_EXPIRED and HOLD_EXPIRED written. */
        EXPIRED,
        /** Nothing to do: a confirm or release won the lock first. */
        SKIPPED,
        /** Its transaction failed; it stays PENDING for the next run. */
        FAILED
    }

    /** Micrometer registry of the application. */
    private final MeterRegistry registry;

    /**
     * Registers every known series at 0: without it increase() misses the
     * first event of each pod (from "missing" to 1).
     * @param meterRegistry Micrometer registry of the application
     */
    public CoinHoldMetrics(MeterRegistry meterRegistry) {
        this.registry = meterRegistry;
        for (CoinHoldCommandType command : CoinHoldCommandType.values()) {
            for (Transport transport : Transport.values()) {
                commandCounter(command, transport, CommandResult.APPLIED, NO_REASON);
                commandCounter(command, transport, CommandResult.DUPLICATE, NO_REASON);
                commandCounter(command, transport, CommandResult.CONFLICT, NO_REASON);
                for (HoldRejectionReason reason : HoldRejectionReason.values()) {
                    commandCounter(command, transport, CommandResult.REJECTED, tag(reason));
                }
            }
        }
        for (RunResult result : RunResult.values()) {
            runCounter(result);
        }
        for (HoldResult result : HoldResult.values()) {
            holdCounter(result);
        }
        for (ParametersResult result : ParametersResult.values()) {
            parametersCounter(result);
        }
    }

    /**
     * Counts an applied command once its transaction commits: if it rolls
     * back, the command is answered as a rejection or retried, so counting
     * right away would add a transition that never existed.
     * @param command command that was applied
     */
    void applied(HoldCommandContext command) {
        afterCommit(command, CommandResult.APPLIED, NO_REASON);
    }

    /**
     * Counts a rejection once its own transaction commits, together with the
     * HOLD_REJECTED reply and the audit line.
     * @param command command that was rejected
     * @param reason reason sent to Market
     */
    void rejected(HoldCommandContext command, HoldRejectionReason reason) {
        afterCommit(command, CommandResult.REJECTED, tag(reason));
    }

    /**
     * Counts a redelivery right away: it runs after both transactions, and the
     * saved reply was already resent.
     * @param command command that arrived again
     */
    void duplicate(HoldCommandContext command) {
        count(commandCounter(command, CommandResult.DUPLICATE, NO_REASON));
    }

    /**
     * Counts a request_id reused by another request: nothing ran or was
     * resent.
     * Counted right away, as a duplicate: no transaction commits it.
     * @param command command that reused the id
     */
    void conflict(HoldCommandContext command) {
        count(commandCounter(command, CommandResult.CONFLICT, NO_REASON));
    }

    /**
     * Counts a run of the expiration job and how each listed hold ended. The
     * job calls it after the per-hold transactions committed.
     * @param run what the run listed, expired and failed
     */
    void runCompleted(CoinHoldExpirationRun run) {
        count(runCounter(RunResult.COMPLETED));
        count(holdCounter(HoldResult.EXPIRED), run.expired());
        count(holdCounter(HoldResult.FAILED), run.failed());
        count(holdCounter(HoldResult.SKIPPED), run.listed() - run.expired() - run.failed());
    }

    /** Counts a run of the expiration job that stopped with an exception. */
    void runFailed() {
        count(runCounter(RunResult.FAILED));
    }

    // As AuditLogger.record: without a real transaction it never commits.
    private void afterCommit(HoldCommandContext command, CommandResult result, String reason) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()
                || !TransactionSynchronizationManager.isActualTransactionActive()) {
            count(commandCounter(command, result, reason));
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                count(commandCounter(command, result, reason));
            }
        });
    }

    // A metric never changes the result: a failure to count is only logged.
    private void count(Counter counter) {
        count(counter, 1);
    }

    private void count(Counter counter, double amount) {
        if (amount <= 0) {
            return;
        }
        try {
            counter.increment(amount);
        } catch (RuntimeException e) {
            log.warn("Could not count {}", counter.getId().getName(), e);
        }
    }

    private Counter commandCounter(HoldCommandContext command, CommandResult result, String reason) {
        return commandCounter(command.commandType(), command.transport(), result, reason);
    }

    private Counter commandCounter(CoinHoldCommandType command, Transport transport, CommandResult result,
                                   String reason) {
        return Counter.builder(COMMANDS)
                .description("Market's coin hold commands by command, transport, result and reason")
                .tag("command", commandTag(command))
                .tag("transport", tag(transport))
                .tag(RESULT_TAG, tag(result))
                .tag("reason", reason)
                .register(registry);
    }

    /**
     * Counts the read of the t08.holds.* values of one organization.
     * @param result how it ended
     */
    public void parametersRead(ParametersResult result) {
        count(parametersCounter(result));
    }

    private Counter parametersCounter(ParametersResult result) {
        return Counter.builder(PARAMETERS_REFRESH)
                .description("Reads of the hold parameters of an organization by result")
                .tag(RESULT_TAG, tag(result))
                .register(registry);
    }

    private Counter runCounter(RunResult result) {
        return Counter.builder(EXPIRATION_RUNS)
                .description("Runs of the coin hold expiration job by result")
                .tag(RESULT_TAG, tag(result))
                .register(registry);
    }

    private Counter holdCounter(HoldResult result) {
        return Counter.builder(EXPIRATION_HOLDS)
                .description("Coin holds listed by the expiration job, by result")
                .tag(RESULT_TAG, tag(result))
                .register(registry);
    }

    // HOLD_CREATE_REQUESTED -> create: the fixed values of the command tag.
    private static String commandTag(CoinHoldCommandType command) {
        return switch (command) {
            case HOLD_CREATE_REQUESTED -> "create";
            case HOLD_INCREASE_REQUESTED -> "increase";
            case HOLD_CONFIRM_REQUESTED -> "confirm";
            case HOLD_RELEASE_REQUESTED -> "release";
            case HOLD_EXPIRY_EXTEND_REQUESTED -> "expiry_extend";
        };
    }

    private static String tag(Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
