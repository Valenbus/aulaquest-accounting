package ar.edu.utn.frc.tup.p4.repositories;

import jakarta.persistence.Query;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.time.Duration;

// SCALE-04 (#528): las consultas de las lecturas de docentes y ADMIN recorren
// una cohorte o una organizacion entera y no tenian tope: con un ledger grande
// una sola podia tener una conexion del pool durante segundos. La hint estandar
// de JPA llega al driver como Statement.setQueryTimeout, que es en segundos
// enteros: por eso el tope se redondea aca hacia arriba a segundos, y un valor
// de 0 (que en JDBC es "sin tope") no se acepta. Al vencer, Connector/J corta
// la consulta con un KILL QUERY en una conexion propia, fuera del pool, y la
// lectura responde 503 (AnalyticReadExceptionHandler). Solo lecturas: una
// escritura cortada a mitad dejaria la transaccion para revertir.
/**
 * Puts the time cap of teacher and admin reads on a query. Only for reads of
 * aggregates of a cohort or an organization; never on a query of a flow that
 * writes.
 */
@Component
public class AnalyticQueries {

    /** Standard JPA hint, in milliseconds. */
    static final String TIMEOUT_HINT = "jakarta.persistence.query.timeout";

    /** Milliseconds in a second: JDBC only takes whole seconds. */
    private static final long MILLIS_PER_SECOND = 1000;
    /**
     * Longest cap accepted: one hour is already far past any Gateway timeout.
     */
    private static final Duration MAX_TIMEOUT = Duration.ofHours(1);

    /** The cap, in milliseconds, a whole number of seconds. */
    private final int timeoutMillis;

    /**
     * Creates the helper from the configuration.
     * @param timeout how long one query of an analytic read may run: more than
     *     zero and at most an hour, rounded up to whole seconds
     */
    public AnalyticQueries(@Value("${app.analytics.query-timeout:5s}") Duration timeout) {
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("app.analytics.query-timeout must be more than zero and at most "
                    + MAX_TIMEOUT);
        }
        long seconds = (timeout.toMillis() + MILLIS_PER_SECOND - 1) / MILLIS_PER_SECOND;
        this.timeoutMillis = (int) (Math.max(1, seconds) * MILLIS_PER_SECOND);
    }

    /**
     * Puts the cap on the query.
     * @param query a read of an analytic endpoint
     * @param <Q> the kind of query, kept so the caller can go on chaining
     * @return the same query
     */
    public <Q extends Query> Q bounded(Q query) {
        query.setHint(TIMEOUT_HINT, timeoutMillis);
        return query;
    }

    /**
     * The cap, for the tests.
     * @return milliseconds
     */
    int capMillis() {
        return timeoutMillis;
    }
}
