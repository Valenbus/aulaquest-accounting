-- =============================================================================
-- STUDENT_ACCOUNTS
-- Fuente: docs/accounting-modelo.md + ESPECIFICACIONES.pdf (project knowledge)
-- =============================================================================
CREATE TABLE student_accounts (
    id                  CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,        -- propiedad de Cursos/Identidad, sin FK cross-service
    course_cohort_id    CHAR(36)        NOT NULL,        -- propiedad de Cursos, sin FK cross-service
    enrollment_id       CHAR(36)        NOT NULL,
    total_balance       DECIMAL(12,2)   NOT NULL DEFAULT 0.00,  -- cacheado editable (ver nota debajo)
    reserved_balance    DECIMAL(12,2)   NOT NULL DEFAULT 0.00,
    current_lives       INT             NOT NULL DEFAULT 0,
    reserved_lives      INT             NOT NULL DEFAULT 0,
    total_lives_lost    INT             NOT NULL DEFAULT 0,     -- desempate de ranking
    deletion_reason     ENUM('STUDENT_UNENROLLED','COURSE_ARCHIVED') NULL,
    deleted_datetime    DATETIME(6)     NULL,
    created_datetime    DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user   CHAR(36)        NOT NULL,
    is_active           TINYINT(1)      NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_student_accounts_enrollment (enrollment_id),
    UNIQUE KEY uq_student_accounts_student_course (student_id, course_cohort_id),
    KEY idx_student_accounts_student (student_id),
    KEY idx_student_accounts_course (course_cohort_id),
    CONSTRAINT chk_student_accounts_reserved_balance_nonneg CHECK (reserved_balance >= 0),
    CONSTRAINT chk_student_accounts_current_lives_nonneg CHECK (current_lives >= 0),
    CONSTRAINT chk_student_accounts_reserved_lives_nonneg CHECK (reserved_lives >= 0),
    CONSTRAINT chk_student_accounts_total_lives_lost_nonneg CHECK (total_lives_lost >= 0)
    -- total_balance SIN check: puede ser negativo por reversiones (caso documentado)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- NOTA 3FN: total_balance/current_lives/total_lives_lost son contadores cacheados
-- y editables por diseño explícito de performance, sincronizados con el ledger
-- dentro de la MISMA transacción que cada asiento (nunca en paso separado).
-- availableBalance SÍ es puramente derivado (total_balance - reserved_balance)
-- y por eso NO se persiste en ninguna tabla.
