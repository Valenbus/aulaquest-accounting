package ar.edu.utn.frc.tup.p4.services.impl.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import ar.edu.utn.frc.tup.p4.dtos.accounts.CourseCohortArchivedEvent;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveJobEntity;
import ar.edu.utn.frc.tup.p4.entity.accounts.CohortArchiveStatus;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.AccountArchivedException;
import ar.edu.utn.frc.tup.p4.exceptions.accounts.InvalidAccountLifecycleEventException;
import ar.edu.utn.frc.tup.p4.repositories.accounts.CohortArchiveJobRepository;
import ar.edu.utn.frc.tup.p4.repositories.accounts.StudentAccountRepository;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAcceptance;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveAccepted;
import ar.edu.utn.frc.tup.p4.services.accounts.CohortArchiveControl;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.AccountEventClaimPort;
import ar.edu.utn.frc.tup.p4.services.accounts.ports.CohortEnrollmentGuardPort;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

/** Cohort control row serializes archive acceptance with enrollment before any account lock. */
@Service
@RequiredArgsConstructor
@ConditionalOnProperty(prefix = "app.accounts", name = "lifecycle-enabled", havingValue = "true")
public class CohortArchiveControlService implements CohortArchiveControl, CohortEnrollmentGuardPort {
    private static final String EVENT_TYPE = "COURSE_COHORT_ARCHIVED";
    private static final int MAX_IDENTIFIER_LENGTH = 128;
    /** processed_events.source_service, where the idempotency claim stores it, is VARCHAR(60). */
    private static final int MAX_PRODUCER_LENGTH = 60;

    private final CohortArchiveJobRepository jobs;
    private final StudentAccountRepository accounts;
    private final AccountEventClaimPort claims;
    private final ApplicationEventPublisher events;

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void requireOpen(String courseCohortId) {
        CohortArchiveJobEntity job = jobs.lockOrCreate(courseCohortId);
        if (job.getStatus() != CohortArchiveStatus.OPEN) {
            throw new AccountArchivedException();
        }
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public CohortArchiveAcceptance accept(CourseCohortArchivedEvent event) {
        validate(event);
        if (!claims.claim(event.eventId(), EVENT_TYPE, event.producer())) {
            events.publishEvent(new CohortArchiveAccepted(event.courseCohortId()));
            return CohortArchiveAcceptance.ALREADY_PROCESSED;
        }
        CohortArchiveJobEntity job = jobs.lockOrCreate(event.courseCohortId());
        if (job.getStatus() == CohortArchiveStatus.COMPLETED) {
            return CohortArchiveAcceptance.ALREADY_COMPLETED;
        }
        if (job.getStatus() == CohortArchiveStatus.PENDING) {
            events.publishEvent(new CohortArchiveAccepted(event.courseCohortId()));
            return CohortArchiveAcceptance.ALREADY_PENDING;
        }
        job.accept(event.eventId(), event.archivedAt());
        jobs.flush();
        events.publishEvent(new CohortArchiveAccepted(event.courseCohortId()));
        return CohortArchiveAcceptance.ACCEPTED;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<CohortArchiveWork> pendingWork(String courseCohortId) {
        return jobs.pendingWork(courseCohortId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<CohortArchiveWork> pendingWork() {
        return jobs.pendingWork();
    }

    @Override
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public boolean completeIfArchived(String courseCohortId) {
        Optional<CohortArchiveJobEntity> locked = jobs.lock(courseCohortId);
        if (locked.isEmpty()) {
            return false;
        }
        CohortArchiveJobEntity job = locked.get();
        if (job.getStatus() == CohortArchiveStatus.COMPLETED) {
            return true;
        }
        if (job.getStatus() != CohortArchiveStatus.PENDING || accounts.hasUnarchivedAccounts(courseCohortId)) {
            return false;
        }
        job.complete(Instant.now());
        jobs.flush();
        return true;
    }

    private void validate(CourseCohortArchivedEvent event) {
        if (event == null || !EVENT_TYPE.equals(event.eventType()) || event.archivedAt() == null) {
            throw new InvalidAccountLifecycleEventException("Invalid COURSE_COHORT_ARCHIVED event");
        }
        identifier(event.eventId());
        identifier(event.courseCohortId());
        identifier(event.producer(), MAX_PRODUCER_LENGTH);
    }

    private void identifier(String value) {
        identifier(value, MAX_IDENTIFIER_LENGTH);
    }

    private void identifier(String value, int maxLength) {
        if (value == null || value.isBlank() || value.length() > maxLength) {
            throw new InvalidAccountLifecycleEventException("Invalid archive event identifier");
        }
    }
}
