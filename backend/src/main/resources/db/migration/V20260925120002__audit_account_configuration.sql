CREATE TABLE life_parameters_audit (
    version BIGINT AUTO_INCREMENT PRIMARY KEY,
    id CHAR(36) NOT NULL,
    parameter_code VARCHAR(6) NOT NULL,
    parameter_version BIGINT NOT NULL,
    initial_lives INT NOT NULL,
    max_lives INT NOT NULL,
    created_datetime DATETIME(6) NOT NULL,
    created_user CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL,
    last_updated_user CHAR(36) NOT NULL,
    is_active TINYINT(1) NOT NULL,
    deleted_datetime DATETIME(6) NULL,
    KEY idx_life_parameters_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE cohort_archive_jobs_audit (
    version BIGINT AUTO_INCREMENT PRIMARY KEY,
    id CHAR(36) NOT NULL,
    course_cohort_id VARCHAR(128) NOT NULL,
    status ENUM('OPEN', 'PENDING', 'COMPLETED') NOT NULL,
    archive_event_id VARCHAR(128) NULL,
    requested_datetime DATETIME(6) NULL,
    completed_datetime DATETIME(6) NULL,
    created_datetime DATETIME(6) NOT NULL,
    created_user CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL,
    last_updated_user CHAR(36) NOT NULL,
    is_active TINYINT(1) NOT NULL,
    deleted_datetime DATETIME(6) NULL,
    KEY idx_cohort_archive_jobs_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$

CREATE TRIGGER trg_life_parameters_ai AFTER INSERT ON life_parameters
FOR EACH ROW
BEGIN
    INSERT INTO life_parameters_audit
        (id, parameter_code, parameter_version, initial_lives, max_lives, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.parameter_code, NEW.parameter_version, NEW.initial_lives, NEW.max_lives,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user,
         NEW.is_active, NEW.deleted_datetime);
END$$

CREATE TRIGGER trg_life_parameters_au AFTER UPDATE ON life_parameters
FOR EACH ROW
BEGIN
    INSERT INTO life_parameters_audit
        (id, parameter_code, parameter_version, initial_lives, max_lives, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.parameter_code, NEW.parameter_version, NEW.initial_lives, NEW.max_lives,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user,
         NEW.is_active, NEW.deleted_datetime);
END$$

CREATE TRIGGER trg_cohort_archive_jobs_ai AFTER INSERT ON cohort_archive_jobs
FOR EACH ROW
BEGIN
    INSERT INTO cohort_archive_jobs_audit
        (id, course_cohort_id, status, archive_event_id, requested_datetime, completed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.course_cohort_id, NEW.status, NEW.archive_event_id, NEW.requested_datetime,
         NEW.completed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active, NEW.deleted_datetime);
END$$

CREATE TRIGGER trg_cohort_archive_jobs_au AFTER UPDATE ON cohort_archive_jobs
FOR EACH ROW
BEGIN
    INSERT INTO cohort_archive_jobs_audit
        (id, course_cohort_id, status, archive_event_id, requested_datetime, completed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active, deleted_datetime)
    VALUES
        (NEW.id, NEW.course_cohort_id, NEW.status, NEW.archive_event_id, NEW.requested_datetime,
         NEW.completed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active, NEW.deleted_datetime);
END$$

DELIMITER ;
