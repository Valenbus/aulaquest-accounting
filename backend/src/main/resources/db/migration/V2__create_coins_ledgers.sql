-- =============================================================================
-- COINS_LEDGERS (inmutable, append-only: sin UPDATE ni DELETE de aplicación)
-- =============================================================================
CREATE TABLE coins_ledgers (
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    amount                  DECIMAL(12,2)   NOT NULL,   -- signo: + crédito, - débito
    balance_after           DECIMAL(12,2)   NOT NULL,
    movement_type           ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL') NOT NULL,
    source_reference_id     CHAR(36)        NOT NULL,   -- orderId o challengeId de origen
    reversion_of_id         CHAR(36)        NULL,
    performed_by_actor_id   CHAR(36)        NULL,       -- solo poblado si movement_type = COINS_REVERSAL
    performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT') NULL,
    description             VARCHAR(100)    NULL,
    created_datetime        DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user       CHAR(36)        NOT NULL,
    is_active               TINYINT(1)      NOT NULL DEFAULT 1,  -- siempre 1: tabla append-only
    PRIMARY KEY (id),
    UNIQUE KEY uq_coins_ledgers_reversion_of (reversion_of_id),
    KEY idx_coins_ledgers_account_created (account_id, created_datetime),
    KEY idx_coins_ledgers_source_ref (source_reference_id),
    CONSTRAINT fk_coins_ledgers_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_coins_ledgers_reversion
        FOREIGN KEY (reversion_of_id) REFERENCES coins_ledgers (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_coins_ledgers_reversal_actor CHECK (
        (movement_type = 'COINS_REVERSAL' AND performed_by_actor_id IS NOT NULL AND performed_by_actor_role IS NOT NULL)
        OR (movement_type <> 'COINS_REVERSAL' AND performed_by_actor_id IS NULL AND performed_by_actor_role IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
-- INVARIANTE de aplicación: ningún asiento se edita ni se borra -- el repository
-- no debe exponer UPDATE/DELETE sobre esta tabla; el trigger de auditoría solo
-- cubre INSERT por ese motivo.
