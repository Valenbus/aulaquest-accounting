CREATE TABLE cohort_archive_jobs (
    id CHAR(36) NOT NULL PRIMARY KEY,
    organization_id CHAR(36) NOT NULL,
    course_cohort_id VARCHAR(128) NOT NULL,
    status VARCHAR(16) NOT NULL,
    archive_event_id VARCHAR(128),
    requested_datetime TIMESTAMP(6) WITH TIME ZONE,
    completed_datetime TIMESTAMP(6) WITH TIME ZONE,
    created_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_user CHAR(36) NOT NULL,
    last_updated_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    last_updated_user CHAR(36) NOT NULL,
    is_active BOOLEAN NOT NULL,
    deleted_datetime TIMESTAMP(6) WITH TIME ZONE,
    CONSTRAINT uq_cohort_archive_jobs_organization_cohort UNIQUE (organization_id, course_cohort_id),
    CONSTRAINT ck_cohort_archive_fields CHECK (
        (status = 'OPEN' AND archive_event_id IS NULL AND requested_datetime IS NULL AND completed_datetime IS NULL)
        OR (status = 'PENDING' AND archive_event_id IS NOT NULL
            AND requested_datetime IS NOT NULL AND completed_datetime IS NULL)
        OR (status = 'COMPLETED' AND archive_event_id IS NOT NULL
            AND requested_datetime IS NOT NULL AND completed_datetime IS NOT NULL)
    )
);
