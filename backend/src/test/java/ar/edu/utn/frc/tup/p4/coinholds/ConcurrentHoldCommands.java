package ar.edu.utn.frc.tup.p4.coinholds;

import ar.edu.utn.frc.tup.p4.support.TestOrganizations;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * Fires several hold commands at once and keeps what happened to each one. Shared by the
 * concurrency test and the benchmark: the threads start together on a latch, never after a fixed
 * wait. A command answers through the outbox, so a call that returns is read there afterwards;
 * here only the exceptions are kept, because in production they are the technical failures that
 * Kafka retries.
 */
final class ConcurrentHoldCommands {

    private static final long WAIT_SECONDS = 120;

    private ConcurrentHoldCommands() {
    }

    /** One command, as the listener receives it. */
    @FunctionalInterface
    interface Call {
        /**
         * Sends the command.
         * @return its event id, to find the reply
         * @throws Exception a technical failure
         */
        String perform() throws Exception;
    }

    /**
     * What happened to one call.
     * @param eventId event id of the command, or null when the call threw
     * @param error simple class name of the exception, or null when it returned
     */
    record Outcome(String eventId, String error) {
    }

    /**
     * The result of a round.
     * @param outcomes one per call
     * @param millis from the start until the last call returned
     */
    record Run(List<Outcome> outcomes, long millis) {

        /** Calls that threw instead of answering. */
        List<Outcome> errors() {
            return outcomes.stream().filter(o -> o.error() != null).toList();
        }

        /** Event ids of the calls that answered. */
        List<String> answered() {
            return outcomes.stream().filter(o -> o.error() == null).map(Outcome::eventId).toList();
        }
    }

    /**
     * Runs every call at once and waits for all of them.
     * @param calls one call per thread
     * @return what happened to each call and how long the round took
     * @throws Exception when a thread does not finish in time
     */
    static Run fire(List<Call> calls) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(calls.size(), TestOrganizations.TEST_ORGANIZATION_THREADS);
        CountDownLatch ready = new CountDownLatch(calls.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<Outcome>> futures = new ArrayList<>();
            for (Call call : calls) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return outcomeOf(call);
                }));
            }
            if (!ready.await(WAIT_SECONDS, TimeUnit.SECONDS)) {
                throw new IllegalStateException("not every call reached the start line in time");
            }
            long begin = System.nanoTime();
            start.countDown();
            List<Outcome> outcomes = new ArrayList<>();
            for (Future<Outcome> future : futures) {
                outcomes.add(future.get(WAIT_SECONDS, TimeUnit.SECONDS));
            }
            return new Run(outcomes, (System.nanoTime() - begin) / 1_000_000);
        } finally {
            pool.shutdownNow();
        }
    }

    private static Outcome outcomeOf(Call call) {
        try {
            return new Outcome(call.perform(), null);
        } catch (Exception e) {
            return new Outcome(null, e.getClass().getSimpleName());
        }
    }
}
