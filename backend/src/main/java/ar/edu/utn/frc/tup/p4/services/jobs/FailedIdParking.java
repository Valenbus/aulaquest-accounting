package ar.edu.utn.frc.tup.p4.services.jobs;

import java.sql.SQLRecoverableException;
import java.sql.SQLTransientException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntFunction;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.RecoverableDataAccessException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.transaction.CannotCreateTransactionException;

// SCALE-09: los jobs de vencimiento listan los vencidos por fecha, en una
// cola global. Si los primeros fallan siempre (un dato roto), ocupan el lote
// entero en cada corrida y nada mas vence. Como el relay con parkedRows, un
// id que falla varias veces seguidas queda apartado un rato: la corrida
// siguiente lista de mas y lo saltea, asi los demas avanzan, y vuelve a
// intentarse cuando se cumple el plazo. Vive en memoria y en cada instancia:
// al reiniciar se intenta otra vez. Solo ordena el trabajo: cada id se sigue
// revalidando bajo el lock de su cuenta.
//
// Revision de #544: una falla de la base (sin conexion, un lock o una consulta
// que vencen) no dice nada del id, asi que no cuenta; y un id recien se aparta
// al tercer fallo seguido. Asi un parpadeo de MySQL no deja 15 minutos sin
// vencer los holds sanos de un lote.
/**
 * Ids that failed in a job, set aside for a while so they do not take the
 * whole batch of every run.
 */
public final class FailedIdParking {

    /** Most ids set aside at once: past that, a failing id is listed as before. */
    public static final int MAX_PARKED = 1000;

    /** Failures in a row of the same id before it is set aside. */
    public static final int FAILURES_TO_PARK = 3;

    /** Most ids with a failure count: past that the counts start again. */
    static final int MAX_COUNTED = 10_000;

    /** What happened with a failed id. */
    public enum Outcome {
        /** A failure of the database, not of the id: not counted. */
        TRANSIENT,
        /** Counted; it is listed again in the next run. */
        COUNTED,
        /** Set aside until its wait ends. */
        PARKED,
        /** It should be set aside, but the parking is full: listed again. */
        FULL
    }

    /** How long a failed id stays aside before it is tried again. */
    private final Duration parkFor;

    /** Ids set aside, with the moment they become eligible again. */
    private final Map<UUID, Instant> parked = new ConcurrentHashMap<>();

    /** Failures in a row of each id not set aside. */
    private final Map<UUID, Integer> failures = new ConcurrentHashMap<>();

    /**
     * Creates an empty parking.
     * @param retryAfter how long a failed id stays aside
     */
    public FailedIdParking(Duration retryAfter) {
        this.parkFor = retryAfter;
    }

    /**
     * Lists the next batch without the ids set aside.
     * @param listing lists up to the given number of due ids, in their order
     * @param batchSize most ids to return
     * @param now moment of the run, to release the ids whose wait ended
     * @return up to batchSize due ids that are not set aside, in the listing order
     */
    public List<UUID> nextBatch(IntFunction<List<UUID>> listing, int batchSize, Instant now) {
        parked.values().removeIf(until -> !until.isAfter(now));
        List<UUID> listed = listing.apply(batchSize + parked.size());
        List<UUID> batch = new ArrayList<>(Math.min(batchSize, listed.size()));
        for (UUID id : listed) {
            if (batch.size() == batchSize) {
                break;
            }
            if (!parked.containsKey(id)) {
                batch.add(id);
            }
        }
        return batch;
    }

    /**
     * Records a failure of an id.
     * @param id the id that failed
     * @param now moment of the failure
     * @param failure what failed
     * @return what happened with it, for the log of the job
     */
    public Outcome failed(UUID id, Instant now, Throwable failure) {
        if (isTransient(failure)) {
            return Outcome.TRANSIENT;
        }
        if (failures.size() >= MAX_COUNTED && !failures.containsKey(id)) {
            failures.clear();
        }
        int count = failures.merge(id, 1, Integer::sum);
        if (count < FAILURES_TO_PARK) {
            return Outcome.COUNTED;
        }
        if (parked.size() >= MAX_PARKED) {
            return Outcome.FULL;
        }
        failures.remove(id);
        parked.put(id, now.plus(parkFor));
        return Outcome.PARKED;
    }

    /**
     * Forgets the failures of an id that went through.
     * @param id the id that did not fail
     */
    public void succeeded(UUID id) {
        failures.remove(id);
    }

    /**
     * When a failed id is tried again, for the log of the job.
     * @param outcome what happened with it
     * @return the text that ends the log line
     */
    public String nextTry(Outcome outcome) {
        return switch (outcome) {
            case PARKED -> "set aside for " + parkFor.toMinutes() + " min after " + FAILURES_TO_PARK
                    + " failures in a row";
            case FULL -> "tried again in the next run: " + MAX_PARKED + " ids are already set aside";
            case TRANSIENT -> "tried again in the next run: the database failed, not the id";
            case COUNTED -> "tried again in the next run";
        };
    }

    /**
     * How many ids are set aside right now.
     * @return the count, for the log of a run
     */
    public int size() {
        return parked.size();
    }

    // The same ones GlobalExceptionHandler answers as SERVICE_BUSY (no
    // connection), plus a lock or a query that timed out, at any depth.
    static boolean isTransient(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof TransientDataAccessException || cause instanceof RecoverableDataAccessException
                    || cause instanceof DataAccessResourceFailureException
                    || cause instanceof CannotCreateTransactionException
                    || cause instanceof SQLTransientException || cause instanceof SQLRecoverableException) {
                return true;
            }
        }
        return false;
    }
}
