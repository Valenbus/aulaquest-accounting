-- =============================================================================
-- LIVES_LEDGERS (inmutable, append-only: sin UPDATE ni DELETE de aplicación)
-- LIFE_REVERSAL queda en el enum a nivel esquema pero es Fase 2: no se implementa.
-- =============================================================================
CREATE TABLE lives_ledgers (
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    quantity                INT             NOT NULL,   -- signo: + crédito, - débito
    lives_after             INT             NOT NULL,
    movement_type           ENUM('CHALLENGE_RECOVERY_CREDIT','LIFE_PURCHASE_CREDIT','CHALLENGE_DEDUCT','LIFE_REVERSAL','INITIAL_CREDIT') NOT NULL,
    source_reference_id     CHAR(36)        NOT NULL,
    reversion_of_id         CHAR(36)        NULL,
    performed_by_actor_id   CHAR(36)        NULL,       -- solo poblado si movement_type = LIFE_REVERSAL
    performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT') NULL,
    description              VARCHAR(100)   NULL,
    created_datetime        DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user       CHAR(36)        NOT NULL,
    is_active                TINYINT(1)     NOT NULL DEFAULT 1,  -- siempre 1: tabla append-only
    PRIMARY KEY (id),
    UNIQUE KEY uq_lives_ledgers_reversion_of (reversion_of_id),
    KEY idx_lives_ledgers_account_created (account_id, created_datetime),
    KEY idx_lives_ledgers_source_ref (source_reference_id),
    CONSTRAINT fk_lives_ledgers_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_lives_ledgers_reversion
        FOREIGN KEY (reversion_of_id) REFERENCES lives_ledgers (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_lives_ledgers_lives_after_nonneg CHECK (lives_after >= 0),
    CONSTRAINT chk_lives_ledgers_reversal_actor CHECK (
        (movement_type = 'LIFE_REVERSAL' AND performed_by_actor_id IS NOT NULL AND performed_by_actor_role IS NOT NULL)
        OR (movement_type <> 'LIFE_REVERSAL' AND performed_by_actor_id IS NULL AND performed_by_actor_role IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
