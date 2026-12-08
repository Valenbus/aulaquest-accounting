package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.AccountKey;
import ar.edu.utn.frc.tup.p4.dtos.accounts.LifeParameters;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentEnrolledEvent;
import ar.edu.utn.frc.tup.p4.dtos.accounts.StudentUnenrolledEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.AccountDeletionReason;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountEnrollmentConflictException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountAccessService;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationContext;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountDeactivationResources;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleAudit;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleMetrics;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleResult;
import ar.edu.utn.frc.tup.p4.services.accounts.AccountLifecycleService;
import ar.edu.utn.frc.tup.p4.services.accounts.LifeParametersProvider;
import ar.edu.utn.frc.tup.p4.services.accounts.StudentAccount;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountInventoryPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CurrentEnrollmentPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.InitialLivesPort;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.Objects;
import java.util.Optional;

/** Coordinates account-owned lifecycle changes; collaborators join the same transaction. */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class AccountLifecycleServiceImpl implements AccountLifecycleService {
    private static final int MAX_IDENTIFIER_LENGTH = 36;
    private static final int MAX_VALIDATION_TYPE_LENGTH = 128;
    private static final String ENROLLED = "STUDENT_ENROLLED";
    private static final String UNENROLLED = "STUDENT_UNENROLLED";

    private final AccountAccessService accounts;
    private final LifeParametersProvider parameters;
    private final InitialLivesPort initialLives;
    private final AccountDeactivationResources deactivationResources;
    private final ObjectProvider<AccountInventoryPort> inventory;
    private final AccountEventClaimPort eventClaims;
    private final CohortEnrollmentGuardPort cohortGuard;
    private final CurrentEnrollmentPort currentEnrollment;
    private final AccountLifecycleAudit audit;
    private final AccountLifecycleMetrics metrics;
    private final PlatformTransactionManager transactions;

    // Not @Transactional: the PAR-12 of a new account is asked to Courses before the transaction, so
    // the HTTP call never runs with the cohort control row locked (requireOpen) or a connection held.
    // The transaction itself is the same as before: READ_COMMITTED, everything or nothing.
    @Override
    public AccountLifecycleResult enroll(StudentEnrolledEvent event) {
        validateEnrollment(event);
        LifeParameters newAccountLives = livesForNewAccount(event.key());
        TransactionTemplate readCommitted = new TransactionTemplate(transactions);
        readCommitted.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        return readCommitted.execute(status -> {
            AccountLifecycleResult result = applyEnrollment(event, newAccountLives);
            metrics.processed(AccountLifecycleMetrics.Action.ENROLL, result);
            return result;
        });
    }

    // Only when there is no account yet: a reactivation or a repeated event needs no lives. Accounts
    // are never deleted, so one seen here is still there inside the transaction. Without an answer of
    // Courses this throws before anything is written: the event is retried and ends in the DLT.
    private LifeParameters livesForNewAccount(AccountKey key) {
        if (accounts.findOptionalByKey(key).isPresent()) {
            return null;
        }
        return parameters.freshForCohort(key.courseCohortId());
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public AccountLifecycleResult unenroll(StudentUnenrolledEvent event) {
        AccountLifecycleResult result = applyUnenrollment(event);
        metrics.processed(AccountLifecycleMetrics.Action.UNENROLL, result);
        return result;
    }

    private AccountLifecycleResult applyEnrollment(StudentEnrolledEvent event, LifeParameters newAccountLives) {
        if (!eventClaims.claim(event.eventId(), ENROLLED, event.producer())) {
            return AccountLifecycleResult.ALREADY_PROCESSED;
        }
        cohortGuard.requireOpen(event.key().courseCohortId());
        currentEnrollment.requireCurrent(event.key(), event.enrollmentId());
        Optional<StudentAccount> existing = accounts.findOptionalByKey(event.key());
        if (existing.isEmpty()) {
            return create(event, newAccountLives);
        }
        StudentAccount account = accounts.lockByKey(event.key());
        if (account.getDeletionReason() == AccountDeletionReason.COURSE_ARCHIVED) {
            throw new AccountArchivedException();
        }
        if (account.isActive()) {
            if (event.enrollmentId().equals(account.getEnrollmentId())) {
                return AccountLifecycleResult.ALREADY_ACTIVE;
            }
            throw new AccountEnrollmentConflictException();
        }
        if (account.getDeletionReason() != AccountDeletionReason.STUDENT_UNENROLLED) {
            throw new IllegalStateException("Inactive account has no valid deletion reason");
        }
        account.reactivate(event.enrollmentId());
        AccountResourcePorts.require(inventory, AccountInventoryPort.class).reactivate(account);
        accounts.saveLocked(account);
        audit.reactivated(account, event.eventId(), event.producer());
        return AccountLifecycleResult.REACTIVATED;
    }

    private AccountLifecycleResult applyUnenrollment(StudentUnenrolledEvent event) {
        validateUnenrollment(event);
        if (!eventClaims.claim(event.eventId(), UNENROLLED, event.producer())) {
            return AccountLifecycleResult.ALREADY_PROCESSED;
        }
        StudentAccount account = accounts.lockByKey(event.key());
        if (account.getDeletionReason() == AccountDeletionReason.COURSE_ARCHIVED) {
            return AccountLifecycleResult.ALREADY_ARCHIVED;
        }
        if (!event.enrollmentId().equals(account.getEnrollmentId())) {
            throw new AccountEnrollmentConflictException();
        }
        if (!account.isActive()) {
            if (account.getDeletionReason() == AccountDeletionReason.STUDENT_UNENROLLED) {
                return AccountLifecycleResult.ALREADY_INACTIVE;
            }
            throw new IllegalStateException("Inactive account has no valid deletion reason");
        }
        deactivationResources.release(account, AccountDeactivationContext.unenrolled(event.eventId(), event.producer()));
        account.deactivate(AccountDeletionReason.STUDENT_UNENROLLED, event.unenrolledAt());
        accounts.saveLocked(account);
        audit.deactivated(account, event.eventId(), event.producer());
        return AccountLifecycleResult.DEACTIVATED;
    }

    private AccountLifecycleResult create(StudentEnrolledEvent event, LifeParameters snapshot) {
        // Read from Courses before the transaction (livesForNewAccount), at most fresh-window old:
        // INITIAL_CREDIT is permanent. Never null here: an account absent then is still absent now.
        Objects.requireNonNull(snapshot, "PAR-12 of the new account");
        StudentAccount account = accounts.create(event.key(), event.enrollmentId(), event.producer());
        initialLives.initialize(account, snapshot, event.enrollmentId());
        accounts.saveLocked(account);
        audit.created(account, event.eventId(), event.producer(), snapshot.initialLives());
        return AccountLifecycleResult.CREATED;
    }

    private void validateEnrollment(StudentEnrolledEvent event) {
        if (event == null || !ENROLLED.equals(event.eventType()) || event.enrolledAt() == null) {
            throw new InvalidAccountLifecycleEventException("Invalid STUDENT_ENROLLED event");
        }
        validateCommon(event.eventId(), event.key(), event.enrollmentId(), event.producer());
        // Optional in the Courses contract and never used by Accounting: only its length is bounded.
        if (event.validationType() != null) {
            identifier(event.validationType(), "validationType", MAX_VALIDATION_TYPE_LENGTH);
        }
    }

    private void validateUnenrollment(StudentUnenrolledEvent event) {
        if (event == null || !UNENROLLED.equals(event.eventType()) || event.unenrolledAt() == null) {
            throw new InvalidAccountLifecycleEventException("Invalid STUDENT_UNENROLLED event");
        }
        validateCommon(event.eventId(), event.key(), event.enrollmentId(), event.producer());
    }

    private void validateCommon(String eventId, AccountKey key, String enrollmentId, String producer) {
        identifier(eventId, "eventId");
        if (key == null) {
            throw new InvalidAccountLifecycleEventException("Account key is required");
        }
        identifier(key.studentId(), "studentId");
        identifier(key.courseCohortId(), "courseCohortId");
        identifier(enrollmentId, "enrollmentId");
        identifier(producer, "producer");
    }

    private void identifier(String value, String field) {
        identifier(value, field, MAX_IDENTIFIER_LENGTH);
    }

    private void identifier(String value, String field, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new InvalidAccountLifecycleEventException("Invalid " + field);
        }
    }
}
