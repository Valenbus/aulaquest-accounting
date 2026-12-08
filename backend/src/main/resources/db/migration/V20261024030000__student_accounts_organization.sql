-- Organization ownership for student accounts and cohort archive jobs.
-- Precondition: every environment is recreated from empty volumes before this
-- release. No environment keeps Flyway history for this service, staging and
-- production included, so the checksum change from editing this migration in
-- place is not reconciled with flyway repair. A database that already applied
-- this version fails validation and must be recreated; do not repair it.
--
-- student_accounts is the aggregate root. Its ledgers, holds, inventory,
-- settlements, and revoked orders inherit the organization through account_id.
-- cohort_archive_jobs has no account parent and keeps the organization of the
-- cohort whose archive it represents.
--
-- The account uniqueness constraints remain global because student_id,
-- enrollment_id, and course_cohort_id are global identifiers. Archive work is
-- unique within an organization.
--
-- The audit triggers enumerate their columns, so they are recreated to copy
-- organization_id. MySQL DDL is not transactional; if a migration fails after
-- dropping a trigger, restore that trigger before retrying the migration.

DROP TRIGGER trg_student_accounts_ai;
DROP TRIGGER trg_student_accounts_au;
DROP TRIGGER trg_cohort_archive_jobs_ai;
DROP TRIGGER trg_cohort_archive_jobs_au;

ALTER TABLE student_accounts
    ADD COLUMN organization_id CHAR(36) NOT NULL AFTER id,
    ADD KEY idx_student_accounts_organization_course (organization_id, course_cohort_id),
    ADD KEY idx_student_accounts_organization_student (organization_id, student_id);
ALTER TABLE student_accounts_audit
    ADD COLUMN organization_id CHAR(36) NOT NULL AFTER id;
ALTER TABLE cohort_archive_jobs
    ADD COLUMN organization_id CHAR(36) NOT NULL AFTER id,
    DROP INDEX uq_cohort_archive_jobs_cohort,
    ADD UNIQUE KEY uq_cohort_archive_jobs_organization_cohort (organization_id, course_cohort_id);
ALTER TABLE cohort_archive_jobs_audit
    ADD COLUMN organization_id CHAR(36) NOT NULL AFTER id;

DELIMITER $$

CREATE TRIGGER trg_student_accounts_ai AFTER INSERT ON student_accounts
FOR EACH ROW
BEGIN
    INSERT INTO student_accounts_audit
        (id, organization_id, student_id, course_cohort_id, enrollment_id, total_balance, reserved_balance,
         current_lives, reserved_lives, total_lives_lost, deletion_reason, deleted_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.student_id, NEW.course_cohort_id, NEW.enrollment_id, NEW.total_balance,
         NEW.reserved_balance, NEW.current_lives, NEW.reserved_lives, NEW.total_lives_lost, NEW.deletion_reason,
         NEW.deleted_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_student_accounts_au AFTER UPDATE ON student_accounts
FOR EACH ROW
BEGIN
    INSERT INTO student_accounts_audit
        (id, organization_id, student_id, course_cohort_id, enrollment_id, total_balance, reserved_balance,
         current_lives, reserved_lives, total_lives_lost, deletion_reason, deleted_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.student_id, NEW.course_cohort_id, NEW.enrollment_id, NEW.total_balance,
         NEW.reserved_balance, NEW.current_lives, NEW.reserved_lives, NEW.total_lives_lost, NEW.deletion_reason,
         NEW.deleted_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_cohort_archive_jobs_ai AFTER INSERT ON cohort_archive_jobs
FOR EACH ROW
BEGIN
    INSERT INTO cohort_archive_jobs_audit
        (id, organization_id, course_cohort_id, status, archive_event_id, requested_datetime, completed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.organization_id, NEW.course_cohort_id, NEW.status, NEW.archive_event_id, NEW.requested_datetime,
         NEW.completed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active, NEW.deleted_datetime);
END$$

CREATE TRIGGER trg_cohort_archive_jobs_au AFTER UPDATE ON cohort_archive_jobs
FOR EACH ROW
BEGIN
    INSERT INTO cohort_archive_jobs_audit
        (id, organization_id, course_cohort_id, status, archive_event_id, requested_datetime, completed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.organization_id, NEW.course_cohort_id, NEW.status, NEW.archive_event_id, NEW.requested_datetime,
         NEW.completed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active, NEW.deleted_datetime);
END$$

DELIMITER ;
