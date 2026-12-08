-- =============================================================================
-- COIN_HOLDS
-- Decisión de equipo (2026-09-22): una orden genera un único hold para siempre;
-- un order_id vencido/liberado no se reprocesa, un reintento llega con un
-- order_id nuevo. Por eso UNIQUE(account_id, order_id) plano alcanza.
-- =============================================================================
CREATE TABLE coin_holds (
    id                  CHAR(36)        NOT NULL,
    account_id          CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,   -- persistido para incluir en eventos de salida
    course_id           CHAR(36)        NOT NULL,   -- ídem
    order_id            CHAR(36)        NOT NULL,
    order_type          ENUM('DIRECT_PURCHASE','AUCTION_BID') NOT NULL,
    amount              DECIMAL(12,2)   NOT NULL,
    status              ENUM('PENDING','COMMITTED','RELEASED') NOT NULL DEFAULT 'PENDING',
    expires_at          DATETIME(6)     NOT NULL,
    release_reason      ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED','ACCOUNT_DEACTIVATED') NULL,
    created_datetime    DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    -- order_id es único sin importar el estado: el hold es una única fila que
    -- transiciona in-place (PENDING -> COMMITTED / RELEASED); increaseHold()
    -- actualiza esa misma fila, nunca crea una nueva.
    UNIQUE KEY uq_coin_holds_account_order (account_id, order_id),
    KEY idx_coin_holds_account (account_id),
    KEY idx_coin_holds_order (order_id),
    KEY idx_coin_holds_status_expires (status, expires_at),
    CONSTRAINT fk_coin_holds_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_coin_holds_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_coin_holds_release_reason CHECK (
        (status = 'RELEASED' AND release_reason IS NOT NULL)
        OR (status <> 'RELEASED' AND release_reason IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
