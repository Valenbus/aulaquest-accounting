-- Persona 6, tests only. Mirrors life_holds as V6 created it and
-- V20261007115809__life_holds_without_expiration.sql left it, for H2:
-- ENUM stays ENUM (the entity maps them natively, as MySQL validates them by type name),
-- DATETIME(6) becomes TIMESTAMP(6), TINYINT(1) becomes BOOLEAN.
-- student_accounts is a minimal stub: only the PK is needed for the life_holds foreign key.
-- Persona 1 owns the real account DDL.
CREATE TABLE student_accounts (
    id CHAR(36) NOT NULL PRIMARY KEY
);

CREATE TABLE life_holds (
    id                    CHAR(36)     NOT NULL PRIMARY KEY,
    account_id            CHAR(36)     NOT NULL,
    student_id            CHAR(36)     NOT NULL,
    course_id             CHAR(36)     NOT NULL,
    challenge_id          CHAR(36)     NOT NULL,
    quantity              INT          DEFAULT 1 NOT NULL,
    status                ENUM('PENDING', 'COMMITTED', 'RELEASED') DEFAULT 'PENDING' NOT NULL,
    release_reason        ENUM('CHALLENGE_APPROVED', 'SHIELD_APPLIED', 'ACCOUNT_DEACTIVATED',
                               'CHALLENGE_ABORTED', 'STALE_RESERVATION'),
    created_datetime      TIMESTAMP(6) NOT NULL,
    created_user          CHAR(36)     NOT NULL,
    last_updated_datetime TIMESTAMP(6) NOT NULL,
    last_updated_user     CHAR(36)     NOT NULL,
    is_active             BOOLEAN      DEFAULT TRUE NOT NULL,
    CONSTRAINT uq_life_holds_account_challenge UNIQUE (account_id, challenge_id),
    CONSTRAINT fk_life_holds_account
        FOREIGN KEY (account_id) REFERENCES student_accounts (id)
        ON UPDATE RESTRICT ON DELETE RESTRICT,
    CONSTRAINT chk_life_holds_quantity_one CHECK (quantity = 1),
    CONSTRAINT chk_life_holds_release_reason CHECK (
        (status = 'RELEASED' AND release_reason IS NOT NULL)
        OR (status <> 'RELEASED' AND release_reason IS NULL)
    )
);
CREATE INDEX idx_life_holds_account ON life_holds (account_id);
CREATE INDEX idx_life_holds_challenge ON life_holds (challenge_id);
