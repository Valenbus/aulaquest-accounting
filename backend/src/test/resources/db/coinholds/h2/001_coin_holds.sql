-- Persona 4, tests only. Manual H2 counterpart of V5__create_coin_holds.sql (plus
-- entity_version from V20261017002106__add_version_to_coin_holds.sql and offer_id/credits_quantity
-- from V20261102120000__coin_holds_purchase_reference.sql):
-- tests run on H2 with Flyway disabled, so this script builds the table instead.
-- Lives in src/test/resources on purpose: it must not ship in the production jar.
-- MySQL ENUM becomes VARCHAR + CHECK and DATETIME(6) becomes TIMESTAMP(6) WITH TIME ZONE.
-- The enum CHECKs use POSITION instead of IN (...): H2 binds a constant IN list to the
-- session that created the table, and fails once that populator connection is closed.
-- UUID columns stay CHAR(36) as in V5 (the entity maps them as CHAR text); String columns
-- are VARCHAR(36) because H2 schema validation, unlike MySQL, rejects CHAR for a String.
-- student_accounts is a minimal stub: only the PK is needed for the foreign key.
CREATE TABLE student_accounts (
    id CHAR(36) NOT NULL PRIMARY KEY
);

CREATE TABLE coin_holds (
    id CHAR(36) NOT NULL,
    account_id CHAR(36) NOT NULL,
    student_id VARCHAR(36) NOT NULL,
    course_id VARCHAR(36) NOT NULL,
    order_id VARCHAR(36) NOT NULL,
    order_type VARCHAR(32) NOT NULL,
    amount DECIMAL(12, 2) NOT NULL,
    status VARCHAR(32) DEFAULT 'PENDING' NOT NULL,
    expires_at TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    release_reason VARCHAR(32),
    offer_id VARCHAR(64),
    credits_quantity INT,
    entity_version BIGINT DEFAULT 0 NOT NULL,
    created_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_user VARCHAR(36) NOT NULL,
    last_updated_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    last_updated_user VARCHAR(36) NOT NULL,
    is_active BOOLEAN DEFAULT TRUE NOT NULL,
    CONSTRAINT pk_coin_holds PRIMARY KEY (id),
    CONSTRAINT uq_coin_holds_account_order UNIQUE (account_id, order_id),
    CONSTRAINT fk_coin_holds_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_coin_holds_order_type CHECK (
        POSITION('|' || order_type || '|' IN '|DIRECT_PURCHASE|AUCTION_BID|COLLECTIVE_PURCHASE|CASINO_BUY_IN|') > 0
    ),
    CONSTRAINT chk_coin_holds_status CHECK (
        POSITION('|' || status || '|' IN '|PENDING|COMMITTED|RELEASED|') > 0
    ),
    CONSTRAINT chk_coin_holds_release_reason_value CHECK (
        release_reason IS NULL OR POSITION('|' || release_reason || '|' IN
            '|AUCTION_LOST|AUCTION_CANCELLED|PURCHASE_NOT_COMPLETED|TTL_EXPIRED|ACCOUNT_DEACTIVATED'
            || '|AUCTION_BID_WITHDRAWN|COLLECTIVE_GOAL_NOT_REACHED|COLLECTIVE_CANCELLED'
            || '|COLLECTIVE_LATE_CONTRIBUTION|PURCHASE_REJECTED|') > 0
    ),
    CONSTRAINT chk_coin_holds_amount_positive CHECK (amount > 0),
    CONSTRAINT chk_coin_holds_offer_id CHECK (offer_id IS NULL OR CHAR_LENGTH(TRIM(offer_id)) > 0),
    CONSTRAINT chk_coin_holds_credits_quantity CHECK (credits_quantity IS NULL OR credits_quantity > 0),
    CONSTRAINT chk_coin_holds_release_reason CHECK (
        (status = 'RELEASED' AND release_reason IS NOT NULL)
        OR (status <> 'RELEASED' AND release_reason IS NULL)
    )
);
CREATE INDEX idx_coin_holds_account ON coin_holds (account_id);
CREATE INDEX idx_coin_holds_order ON coin_holds (order_id);
CREATE INDEX idx_coin_holds_status_expires ON coin_holds (status, expires_at);
