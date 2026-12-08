package ar.edu.utn.frc.tup.p4.repositories;

import jakarta.persistence.PersistenceException;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.orm.jpa.vendor.HibernateJpaDialect;

import java.sql.SQLException;

/**
 * Translates a failed persist and flush. Only SQLState class 23 is a
 * constraint violation; a lock timeout, a deadlock or a lost connection
 * keeps Spring's translation (contention: 503 over HTTP). #516, COIN-05.
 */
public final class PersistenceFailures {

    /** SQLState class of an integrity constraint violation. */
    private static final String INTEGRITY_CONSTRAINT_CLASS = "23";
    /** Spring's translation of JPA and Hibernate exceptions, stateless. */
    private static final HibernateJpaDialect DIALECT = new HibernateJpaDialect();

    private PersistenceFailures() {
    }

    /**
     * Translates a failed write.
     * @param failure exception thrown by persist or flush
     * @param constraintMessage message for a real constraint violation
     * @return the exception to throw, never null
     */
    public static RuntimeException translate(PersistenceException failure,
                                             String constraintMessage) {
        if (isConstraintViolation(failure)) {
            return new DataIntegrityViolationException(constraintMessage, failure);
        }
        DataAccessException translated = DIALECT.translateExceptionIfPossible(failure);
        return translated != null ? translated : failure;
    }

    /**
     * Whether an SQLException in the cause chain has an SQLState of class 23.
     * @param failure exception to inspect
     * @return true for a real constraint violation
     */
    static boolean isConstraintViolation(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql && sql.getSQLState() != null
                    && sql.getSQLState().startsWith(INTEGRITY_CONSTRAINT_CLASS)) {
                return true;
            }
        }
        return false;
    }
}
