package ar.edu.utn.frc.tup.p4.entity.accounts;

import ar.edu.utn.frc.tup.p4.dtos.accounts.CohortArchiveWork;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Person-1 cohort gate and durable archive work record. */
@Entity(name = "CohortArchiveJobEntity")
@Table(name = "cohort_archive_jobs", uniqueConstraints =
        @UniqueConstraint(name = "uq_cohort_archive_jobs_organization_cohort",
                columnNames = {"organization_id", "course_cohort_id"}))
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class CohortArchiveJobEntity {
    private static final int STATUS_LENGTH = 16;
    private static final int UUID_LENGTH = 36;
    private static final int IDENTIFIER_LENGTH = 128;
    private static final String PROCESS_USER = "00000000-0000-0000-0000-000000000000";

    @Id
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "course_cohort_id", nullable = false, updatable = false, length = IDENTIFIER_LENGTH)
    private String courseCohortId;

    /** Organization of the cohort, from the message that opened the job; never changes. */
    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "organization_id", nullable = false, updatable = false, length = UUID_LENGTH)
    private String organizationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = STATUS_LENGTH)
    private CohortArchiveStatus status;

    @Column(name = "archive_event_id", length = IDENTIFIER_LENGTH)
    private String archiveEventId;

    @Column(name = "requested_datetime")
    private Instant requestedAt;

    @Column(name = "completed_datetime")
    private Instant completedAt;

    @Column(name = "created_datetime", nullable = false, updatable = false)
    private Instant createdDatetime;

    @Column(name = "last_updated_datetime", nullable = false)
    private Instant lastUpdatedDatetime;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "created_user", nullable = false, updatable = false, length = UUID_LENGTH)
    private String createdUser;

    @JdbcTypeCode(SqlTypes.CHAR)
    @Column(name = "last_updated_user", nullable = false, length = UUID_LENGTH)
    private String lastUpdatedUser;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    @Column(name = "deleted_datetime")
    private Instant deletedDatetime;

    public static CohortArchiveJobEntity open(String organizationId, String courseCohortId) {
        if (courseCohortId == null || courseCohortId.isBlank() || courseCohortId.length() > IDENTIFIER_LENGTH) {
            throw new IllegalArgumentException("Invalid course cohort identifier");
        }
        if (organizationId == null || organizationId.length() != UUID_LENGTH) {
            throw new IllegalArgumentException("Invalid organization identifier");
        }
        CohortArchiveJobEntity job = new CohortArchiveJobEntity();
        job.id = UUID.randomUUID();
        job.organizationId = organizationId;
        job.courseCohortId = courseCohortId;
        job.status = CohortArchiveStatus.OPEN;
        job.createdUser = PROCESS_USER;
        job.lastUpdatedUser = PROCESS_USER;
        job.active = true;
        return job;
    }

    public void accept(String eventId, Instant archivedAt) {
        if (status != CohortArchiveStatus.OPEN) {
            return;
        }
        archiveEventId = Objects.requireNonNull(eventId, "eventId");
        requestedAt = Objects.requireNonNull(archivedAt, "archivedAt");
        status = CohortArchiveStatus.PENDING;
    }

    public void complete(Instant completedTime) {
        if (status == CohortArchiveStatus.PENDING) {
            completedAt = Objects.requireNonNull(completedTime, "completedTime");
            status = CohortArchiveStatus.COMPLETED;
        }
    }

    public CohortArchiveWork pendingWork() {
        if (status != CohortArchiveStatus.PENDING) {
            throw new IllegalStateException("Cohort has no pending archive work");
        }
        return new CohortArchiveWork(organizationId, courseCohortId, requestedAt);
    }

    @PrePersist
    void onCreate() {
        createdDatetime = Instant.now();
        lastUpdatedDatetime = createdDatetime;
    }

    @PreUpdate
    void onUpdate() {
        lastUpdatedDatetime = Instant.now();
    }
}
