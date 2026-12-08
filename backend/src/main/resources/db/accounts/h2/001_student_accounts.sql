-- Persona 1 only. Apply once on an empty H2 schema; not an automatic shared-environment migration.
CREATE TABLE student_accounts (
    id CHAR(36) NOT NULL PRIMARY KEY,
    organization_id CHAR(36) NOT NULL,
    student_id CHAR(36) NOT NULL,
    course_cohort_id CHAR(36) NOT NULL,
    enrollment_id CHAR(36) NOT NULL,
    total_balance DECIMAL(12, 2) NOT NULL,
    reserved_balance DECIMAL(12, 2) NOT NULL,
    current_lives INTEGER NOT NULL,
    reserved_lives INTEGER NOT NULL,
    total_lives_lost INTEGER NOT NULL,
    is_active BOOLEAN NOT NULL,
    deletion_reason VARCHAR(32),
    deleted_datetime TIMESTAMP(6) WITH TIME ZONE,
    created_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    last_updated_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_user CHAR(36) NOT NULL,
    last_updated_user CHAR(36) NOT NULL,
    CONSTRAINT uq_student_accounts_enrollment UNIQUE (enrollment_id),
    CONSTRAINT uq_account_student_cohort UNIQUE (student_id, course_cohort_id),
    CONSTRAINT ck_account_values CHECK (
        reserved_balance >= 0 AND current_lives >= 0 AND reserved_lives >= 0 AND total_lives_lost >= 0
    ),
    CONSTRAINT ck_account_reason CHECK (CASE
        WHEN deletion_reason IS NULL THEN TRUE
        WHEN deletion_reason = 'STUDENT_UNENROLLED' THEN TRUE
        WHEN deletion_reason = 'COURSE_ARCHIVED' THEN TRUE
        ELSE FALSE END)
);
CREATE INDEX ix_account_cohort_id ON student_accounts (course_cohort_id, id);
