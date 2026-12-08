CREATE TABLE cohort_archive_jobs (
    id CHAR(36) NOT NULL,
    course_cohort_id VARCHAR(128) NOT NULL,
    status ENUM('OPEN', 'PENDING', 'COMPLETED') NOT NULL,
    archive_event_id VARCHAR(128) NULL,
    requested_datetime DATETIME(6) NULL,
    completed_datetime DATETIME(6) NULL,
    created_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user CHAR(36) NOT NULL,
    is_active TINYINT(1) NOT NULL DEFAULT 1,
    deleted_datetime DATETIME(6) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_cohort_archive_jobs_cohort (course_cohort_id),
    CONSTRAINT ck_cohort_archive_fields CHECK (
        (status = 'OPEN' AND archive_event_id IS NULL AND requested_datetime IS NULL AND completed_datetime IS NULL)
        OR (status = 'PENDING' AND archive_event_id IS NOT NULL
            AND requested_datetime IS NOT NULL AND completed_datetime IS NULL)
        OR (status = 'COMPLETED' AND archive_event_id IS NOT NULL
            AND requested_datetime IS NOT NULL AND completed_datetime IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
