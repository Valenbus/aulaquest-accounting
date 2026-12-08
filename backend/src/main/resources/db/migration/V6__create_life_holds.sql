-- =============================================================================
-- LIFE_HOLDS
-- Mismo criterio de unicidad que coin_holds (ver V5).
-- =============================================================================
CREATE TABLE life_holds (
    id                  CHAR(36)        NOT NULL,
    account_id          CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,   -- persistido para incluir en eventos de salida
    course_id           CHAR(36)        NOT NULL,   -- ídem
    challenge_id        CHAR(36)        NOT NULL,
    quantity            INT             NOT NULL DEFAULT 1,
    status              ENUM('PENDING','COMMITTED','RELEASED') NOT NULL DEFAULT 'PENDING',
    expires_at          DATETIME(6)     NOT NULL,
    release_reason      ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','TTL_EXPIRED','ACCOUNT_DEACTIVATED','CHALLENGE_CANCELLED') NULL,
    created_datetime    DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    -- challenge_id único sin importar el estado, mismo criterio que coin_holds
    UNIQUE KEY uq_life_holds_account_challenge (account_id, challenge_id),
    KEY idx_life_holds_account (account_id),
    KEY idx_life_holds_challenge (challenge_id),
    KEY idx_life_holds_status_expires (status, expires_at),
    CONSTRAINT fk_life_holds_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_life_holds_quantity_one CHECK (quantity = 1),
    CONSTRAINT chk_life_holds_release_reason CHECK (
        (status = 'RELEASED' AND release_reason IS NOT NULL)
        OR (status <> 'RELEASED' AND release_reason IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
