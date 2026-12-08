package ar.edu.utn.frc.tup.p4.repositories;

import jakarta.persistence.PersistenceException;
import org.hibernate.exception.ConstraintViolationException;
import org.hibernate.exception.LockAcquisitionException;
import org.hibernate.exception.LockTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;

import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A flush failure is a constraint violation only with SQLState class 23 (#516, COIN-05). */
class PersistenceFailuresTest {

    private static final String MESSAGE = "Ledger entry violates a database constraint";

    @Test
    void aDuplicateKeyIsADataIntegrityViolation() {
        SQLException duplicate = new SQLException("Duplicate entry", "23000", 1062);
        PersistenceException failure = new ConstraintViolationException("insert failed", duplicate, "uq_x");

        RuntimeException translated = PersistenceFailures.translate(failure, MESSAGE);

        assertInstanceOf(DataIntegrityViolationException.class, translated);
        assertEquals(MESSAGE, translated.getMessage());
        assertSame(failure, translated.getCause());
    }

    @Test
    void aLockWaitTimeoutIsContentionNotAConstraint() {
        SQLException timeout = new SQLException("Lock wait timeout exceeded", "HY000", 1205);

        RuntimeException translated = PersistenceFailures.translate(
                new LockTimeoutException("flush failed", timeout), MESSAGE);

        assertInstanceOf(PessimisticLockingFailureException.class, translated);
        assertFalse(translated.getMessage().contains("constraint"), translated.getMessage());
    }

    @Test
    void aDeadlockIsContentionNotAConstraint() {
        SQLException deadlock = new SQLException("Deadlock found", "40001", 1213);

        RuntimeException translated = PersistenceFailures.translate(
                new LockAcquisitionException("flush failed", deadlock), MESSAGE);

        assertInstanceOf(PessimisticLockingFailureException.class, translated);
    }

    @Test
    void anUnknownFailureIsNeverCalledAConstraint() {
        RuntimeException translated = PersistenceFailures.translate(
                new PersistenceException("connection lost"), MESSAGE);

        assertFalse(translated instanceof DataIntegrityViolationException, translated.toString());
    }
}
