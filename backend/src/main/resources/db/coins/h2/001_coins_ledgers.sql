-- Persona 2 only. Apply once on an empty H2 schema; not an automatic shared-environment migration.
-- Mirrors V1__create_student_accounts.sql / V2__create_coins_ledgers.sql / V11 for H2
-- (plus the later columns, such as result_revision of V20261107153842):
-- MySQL ENUM becomes VARCHAR + CHECK, DATETIME(6) becomes TIMESTAMP WITH TIME ZONE.
-- CHAR(36) stays CHAR(36): mapping it to H2 UUID hid a MySQL schema-validation failure.
-- student_accounts is a minimal stub: only the PK is needed for the coins_ledgers foreign keys.
-- Persona 1 owns the real account DDL (src/main/resources/db/accounts/h2/).
CREATE TABLE student_accounts (
    id CHAR(36) NOT NULL PRIMARY KEY
);

CREATE TABLE coins_ledgers (
    id CHAR(36) NOT NULL PRIMARY KEY,
    account_id CHAR(36) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    balance_after DECIMAL(12, 2) NOT NULL,
    movement_type VARCHAR(32) NOT NULL,
    source_reference_id VARCHAR(36) NOT NULL,
    reversion_of_id CHAR(36),
    performed_by_actor_id CHAR(36),
    performed_by_actor_role VARCHAR(16),
    description VARCHAR(100),
    result_revision INT,
    created_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_user VARCHAR(36) NOT NULL,
    last_updated_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    last_updated_user VARCHAR(36) NOT NULL,
    is_active BOOLEAN NOT NULL,
    CONSTRAINT uq_coins_ledgers_reversion_of UNIQUE (reversion_of_id),
    CONSTRAINT fk_coins_ledgers_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_coins_ledgers_reversion
        FOREIGN KEY (reversion_of_id) REFERENCES coins_ledgers (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_coins_ledgers_movement_type CHECK (
        POSITION('|' || movement_type || '|' IN '|CHALLENGE_CREDIT|CHALLENGE_BONUS_CREDIT|DIRECT_PURCHASE_DEBIT|AUCTION_WIN_DEBIT|AUCTION_LOSING_BID_DEBIT|COLLECTIVE_PURCHASE_DEBIT|COLLECTIVE_FORFEIT_DEBIT|CHALLENGE_ADJUSTMENT_CREDIT|CHALLENGE_ADJUSTMENT_DEBIT|CHEST_REWARD_CREDIT|CHEST_COIN_PRIZE_CREDIT|CASINO_BUY_IN_DEBIT|CASINO_PAYOUT_CREDIT|MANUAL_GRANT_CREDIT|MANUAL_GRANT_DEBIT|COINS_REVERSAL|') > 0
    ),
    CONSTRAINT chk_coins_ledgers_performed_by_actor CHECK (
        (POSITION('|' || movement_type || '|' IN '|COINS_REVERSAL|MANUAL_GRANT_CREDIT|MANUAL_GRANT_DEBIT|') > 0
            AND performed_by_actor_id IS NOT NULL AND performed_by_actor_role IS NOT NULL)
        OR (POSITION('|' || movement_type || '|' IN '|COINS_REVERSAL|MANUAL_GRANT_CREDIT|MANUAL_GRANT_DEBIT|') = 0
            AND performed_by_actor_id IS NULL AND performed_by_actor_role IS NULL)
    ),
    CONSTRAINT chk_coins_ledgers_result_revision CHECK (
        result_revision IS NULL
        OR (result_revision >= 1
            AND POSITION('|' || movement_type || '|' IN '|CHALLENGE_ADJUSTMENT_CREDIT|CHALLENGE_ADJUSTMENT_DEBIT|') > 0)
    ),
    -- V20261117184244: sign per movement type and the reversal link. The immutability triggers
    -- (BEFORE INSERT/UPDATE/DELETE) are MySQL only: H2 triggers are Java classes.
    CONSTRAINT chk_coins_ledgers_amount_sign CHECK (
        (POSITION('|' || movement_type || '|' IN '|CHALLENGE_CREDIT|CHALLENGE_BONUS_CREDIT|CHALLENGE_ADJUSTMENT_CREDIT|CHEST_REWARD_CREDIT|CHEST_COIN_PRIZE_CREDIT|MANUAL_GRANT_CREDIT|CASINO_PAYOUT_CREDIT|') > 0
            AND amount > 0)
        OR (POSITION('|' || movement_type || '|' IN '|DIRECT_PURCHASE_DEBIT|AUCTION_WIN_DEBIT|AUCTION_LOSING_BID_DEBIT|COLLECTIVE_PURCHASE_DEBIT|COLLECTIVE_FORFEIT_DEBIT|CHALLENGE_ADJUSTMENT_DEBIT|MANUAL_GRANT_DEBIT|CASINO_BUY_IN_DEBIT|') > 0
            AND amount < 0)
        OR (movement_type = 'COINS_REVERSAL' AND amount <> 0)
    ),
    CONSTRAINT chk_coins_ledgers_reversion_link CHECK (
        (movement_type = 'COINS_REVERSAL' AND reversion_of_id IS NOT NULL)
        OR (movement_type <> 'COINS_REVERSAL' AND reversion_of_id IS NULL)
    ),
    CONSTRAINT chk_coins_ledgers_role CHECK (
        performed_by_actor_role IS NULL
        OR POSITION('|' || performed_by_actor_role || '|' IN '|ADMIN|GESTOR|PROFESSOR|STUDENT|SERVICE|') > 0
    )
);
CREATE INDEX idx_coins_ledgers_account_created ON coins_ledgers (account_id, created_datetime, id);
CREATE INDEX idx_coins_ledgers_source_ref ON coins_ledgers (source_reference_id);
CREATE INDEX idx_coins_ledgers_movement_created ON coins_ledgers (movement_type, created_datetime, id);
