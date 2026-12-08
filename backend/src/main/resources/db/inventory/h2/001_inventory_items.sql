-- Persona 5 only. Apply once on an empty H2 schema; not an automatic shared-environment migration.
-- Mirrors V1__create_student_accounts.sql / V4__create_inventory_items.sql for H2:
-- MySQL ENUM becomes VARCHAR + CHECK, DATETIME(6) becomes TIMESTAMP WITH TIME ZONE. CHAR(36) stays
-- CHAR(36) like in MySQL: the UUID columns are mapped as CHAR, and a UUID type here hid a MySQL-only failure.
-- student_accounts is a minimal stub: only the PK is needed for the inventory_items foreign key.
-- Persona 1 owns the real account DDL (src/main/resources/db/accounts/h2/).
CREATE TABLE student_accounts (
    id CHAR(36) NOT NULL PRIMARY KEY
);

CREATE TABLE inventory_items (
    id CHAR(36) NOT NULL PRIMARY KEY,
    account_id CHAR(36) NOT NULL,
    catalog_item_id VARCHAR(36) NOT NULL,
    item_name VARCHAR(50) NOT NULL,
    item_type VARCHAR(50) NOT NULL,
    item_effect VARCHAR(50) NOT NULL,
    applicable_challenge_scope VARCHAR(32) NOT NULL,
    usable_in_exams BOOLEAN DEFAULT TRUE NOT NULL,
    icon_shape INTEGER,
    icon_variant VARCHAR(16),
    consumption_rule VARCHAR(32),
    multiplier DECIMAL(6,2),
    order_id VARCHAR(36) NOT NULL,
    status VARCHAR(32) NOT NULL,
    max_charges INTEGER,
    remaining_uses INTEGER,
    duration_minutes INTEGER,
    expires_datetime TIMESTAMP(6) WITH TIME ZONE,
    equipped_row VARCHAR(32),
    reserved_challenge_id VARCHAR(36),
    consumed_challenge_id VARCHAR(36),
    consumed_datetime TIMESTAMP(6) WITH TIME ZONE,
    created_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    created_user VARCHAR(36) NOT NULL,
    last_updated_datetime TIMESTAMP(6) WITH TIME ZONE NOT NULL,
    last_updated_user VARCHAR(36) NOT NULL,
    is_active BOOLEAN NOT NULL,
    CONSTRAINT fk_inventory_items_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_inventory_items_status CHECK (
        POSITION('|' || status || '|' IN '|AVAILABLE|EQUIPPED|RESERVED|CONSUMED|REVOKED|') > 0
    ),
    -- Mirrors V20261101235411__inventory_items_consumption_rule.sql (tpi-accounting#148).
    CONSTRAINT chk_inventory_items_consumption_rule CHECK (
        consumption_rule IS NULL
        OR POSITION('|' || consumption_rule || '|' IN '|ALWAYS_CONSUME|CONSUME_ON_PASS_ONLY|') > 0
    ),
    -- NO_EXAMS was removed by V20261108003000__inventory_items_usable_in_exams.sql (tpi-market#352)
    -- and the scope is required since V20261108003100__inventory_items_all_challenges_row.sql.
    CONSTRAINT chk_inventory_items_scope CHECK (
        POSITION('|' || applicable_challenge_scope || '|' IN '|ALL|PRACTICAL_ONLY|THEORETICAL_ONLY|') > 0
    ),
    -- Mirrors V20261031134916__inventory_items_equipped_row.sql. No IN (...) list: in a CHECK,
    -- H2 compares it with the session of the connection that created the table, which the
    -- populator already closed, and every insert fails.
    CONSTRAINT chk_inventory_items_equipped_row_value CHECK (
        equipped_row IS NULL
        OR POSITION('|' || equipped_row || '|' IN '|PRACTICAL|THEORETICAL|ALL_CHALLENGES|') > 0
    ),
    -- Mirrors V20261108003100__inventory_items_all_challenges_row.sql: ALL_CHALLENGES only
    -- for an item of scope ALL.
    CONSTRAINT chk_inventory_items_all_challenges_row CHECK (
        equipped_row IS NULL OR equipped_row <> 'ALL_CHALLENGES' OR applicable_challenge_scope = 'ALL'
    ),
    CONSTRAINT chk_inventory_items_equipped_row CHECK (
        (status = 'EQUIPPED' AND equipped_row IS NOT NULL)
        OR status = 'RESERVED'
        OR (status <> 'EQUIPPED' AND status <> 'RESERVED' AND equipped_row IS NULL)
    ),
    -- Mirrors V20261105143000__inventory_items_time_based.sql and V20261122211500 (tpi-accounting#447):
    -- a charges item has max_charges and remaining_uses, a time based one has duration_minutes
    -- and optional expires_datetime (set on first equip), never a mix.
    CONSTRAINT chk_inventory_items_charges_or_duration CHECK (
        (max_charges IS NOT NULL AND remaining_uses IS NOT NULL
            AND duration_minutes IS NULL AND expires_datetime IS NULL)
        OR (max_charges IS NULL AND remaining_uses IS NULL
            AND duration_minutes IS NOT NULL AND duration_minutes > 0)
    ),
    CONSTRAINT chk_inventory_items_max_charges_positive CHECK (max_charges > 0),
    CONSTRAINT chk_inventory_items_remaining_uses_range CHECK (remaining_uses >= 0 AND remaining_uses <= max_charges),
    CONSTRAINT chk_inventory_items_reserved CHECK (
        (status = 'RESERVED' AND reserved_challenge_id IS NOT NULL)
        OR (status <> 'RESERVED' AND reserved_challenge_id IS NULL)
    ),
    -- Mirrors V20261106160147__inventory_time_based_expiry.sql (tpi-accounting#447): only an
    -- item with charges needs the challenge that used it up; a time based one may end with none.
    CONSTRAINT chk_inventory_items_consumed CHECK (
        (status = 'CONSUMED'
            AND ((remaining_uses IS NOT NULL AND remaining_uses = 0 AND consumed_challenge_id IS NOT NULL)
                OR (remaining_uses IS NULL AND duration_minutes IS NOT NULL)))
        OR (status <> 'CONSUMED' AND consumed_challenge_id IS NULL)
    )
);
CREATE INDEX idx_inventory_items_account ON inventory_items (account_id);
CREATE INDEX idx_inventory_items_catalog_item ON inventory_items (catalog_item_id);
CREATE INDEX idx_inventory_items_order ON inventory_items (order_id);
CREATE UNIQUE INDEX uq_inventory_items_account_order ON inventory_items (account_id, order_id);
CREATE INDEX idx_inventory_items_status ON inventory_items (status);
CREATE INDEX idx_inventory_items_status_expires ON inventory_items (status, expires_datetime);

-- Mirrors V20261020145753__create_inventory_item_transitions.sql and its later migrations
-- (V20261021100000, V20261023200200, V20261027120000): ENUM becomes VARCHAR + CHECK.
-- The audit mirror and its trigger are MySQL-only and are not needed to validate the entity.
CREATE TABLE inventory_item_transitions (
    id CHAR(36) NOT NULL PRIMARY KEY,
    account_id CHAR(36) NOT NULL,
    item_id CHAR(36) NOT NULL,
    challenge_id CHAR(36),
    transition_type VARCHAR(32) NOT NULL,
    from_status VARCHAR(16),
    to_status VARCHAR(16) NOT NULL,
    charge_spent BOOLEAN NOT NULL DEFAULT FALSE,
    remaining_uses_after INTEGER,
    result_revision INTEGER,
    created_datetime TIMESTAMP(6) NOT NULL,
    created_user CHAR(36) NOT NULL,
    last_updated_datetime TIMESTAMP(6) NOT NULL,
    last_updated_user CHAR(36) NOT NULL,
    is_active BOOLEAN NOT NULL,
    -- MySQL uses a functional UNIQUE with COALESCE for nullable key parts;
    -- H2 gets the same with generated columns, because its UNIQUE treats NULLs as different.
    challenge_key CHAR(36) GENERATED ALWAYS AS (COALESCE(challenge_id, '')),
    result_revision_key INTEGER GENERATED ALWAYS AS (COALESCE(result_revision, 0)),
    CONSTRAINT uq_inventory_item_transitions_item_challenge_type
        UNIQUE (item_id, challenge_key, transition_type, result_revision_key),
    CONSTRAINT fk_inventory_item_transitions_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT fk_inventory_item_transitions_item
        FOREIGN KEY (item_id) REFERENCES inventory_items (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE', 'EQUIPPED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE', 'EQUIPPED', 'CONSUMED'))
        -- Mirrors V20261123151129__late_closure_after_stale_release.sql (#588): a late closure
        -- resolves an item that the stale reservation job already put back in its row.
        OR (transition_type = 'RESOLVED' AND from_status IN ('AVAILABLE', 'EQUIPPED')
            AND (to_status = from_status OR to_status = 'CONSUMED'))
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED' AND to_status = 'RESERVED'
            AND charge_spent = TRUE)
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE', 'EQUIPPED', 'RESERVED')
            AND (to_status = from_status OR to_status = 'CONSUMED'))
        OR (transition_type = 'ACQUIRED' AND from_status IS NULL AND to_status = 'AVAILABLE')
        OR (transition_type = 'REVOKED' AND from_status IN ('AVAILABLE', 'EQUIPPED') AND to_status = 'REVOKED')
        OR (transition_type = 'EXPIRED' AND from_status IN ('AVAILABLE', 'EQUIPPED') AND to_status = 'CONSUMED')
    ),
    CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = FALSE OR transition_type IN ('RESOLVED', 'RECTIFICATION_SPENT'))
        AND (transition_type <> 'RECTIFICATION_SPENT' OR charge_spent = TRUE)
        -- Mirrors V20261106160147__inventory_time_based_expiry.sql (tpi-accounting#447): a time
        -- based item ends with RESOLVED or EXPIRED, no charge spent and no remaining_uses_after.
        AND (transition_type <> 'EXPIRED' OR (charge_spent = FALSE AND remaining_uses_after IS NULL))
        AND (to_status <> 'CONSUMED'
            OR (charge_spent = TRUE AND remaining_uses_after IS NOT NULL AND remaining_uses_after = 0)
            OR (transition_type IN ('RESOLVED', 'EXPIRED') AND charge_spent = FALSE
                AND remaining_uses_after IS NULL))
        AND (charge_spent = FALSE
            OR (remaining_uses_after IS NOT NULL AND (to_status = 'CONSUMED' OR remaining_uses_after > 0)))
    ),
    CONSTRAINT chk_inventory_item_transitions_revision CHECK (
        (transition_type IN ('RECTIFICATION_SPENT', 'RECTIFICATION_RESTORED')) = (result_revision IS NOT NULL)
        AND (result_revision IS NULL OR result_revision >= 1)
    ),
    CONSTRAINT chk_inventory_item_transitions_challenge CHECK (
        (transition_type IN ('ACQUIRED', 'REVOKED', 'EXPIRED')) = (challenge_id IS NULL)
    ),
    CONSTRAINT chk_inventory_item_transitions_remaining CHECK (remaining_uses_after >= 0)
);
CREATE INDEX idx_inventory_item_transitions_account_challenge
    ON inventory_item_transitions (account_id, challenge_id);
CREATE INDEX idx_inventory_item_transitions_account_created
    ON inventory_item_transitions (account_id, created_datetime);
