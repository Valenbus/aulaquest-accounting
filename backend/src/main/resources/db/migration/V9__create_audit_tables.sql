-- =============================================================================
-- AUDITORÍA: tablas espejo <tabla>_audit + version (BIGINT AUTO_INCREMENT)
-- Normativa de cátedra: tabla espejo con los mismos campos + version.
-- =============================================================================

CREATE TABLE student_accounts_audit (
    version             BIGINT AUTO_INCREMENT,
    id                  CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,
    course_cohort_id    CHAR(36)        NOT NULL,
    enrollment_id       CHAR(36)        NOT NULL,
    total_balance       DECIMAL(12,2)   NOT NULL,
    reserved_balance    DECIMAL(12,2)   NOT NULL,
    current_lives       INT             NOT NULL,
    reserved_lives      INT             NOT NULL,
    total_lives_lost    INT             NOT NULL,
    deletion_reason     ENUM('STUDENT_UNENROLLED','COURSE_ARCHIVED') NULL,
    deleted_datetime    DATETIME(6)     NULL,
    created_datetime    DATETIME(6)     NOT NULL,
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL,
    last_updated_user   CHAR(36)        NOT NULL,
    is_active           TINYINT(1)      NOT NULL,
    PRIMARY KEY (version),
    KEY idx_student_accounts_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE coins_ledgers_audit (
    version                 BIGINT AUTO_INCREMENT,
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    amount                  DECIMAL(12,2)   NOT NULL,
    balance_after           DECIMAL(12,2)   NOT NULL,
    movement_type           ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL') NOT NULL,
    source_reference_id     CHAR(36)        NOT NULL,
    reversion_of_id         CHAR(36)        NULL,
    performed_by_actor_id   CHAR(36)        NULL,
    performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT') NULL,
    description              VARCHAR(100)   NULL,
    created_datetime        DATETIME(6)     NOT NULL,
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL,
    last_updated_user       CHAR(36)        NOT NULL,
    is_active                TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_coins_ledgers_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE lives_ledgers_audit (
    version                 BIGINT AUTO_INCREMENT,
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    quantity                INT             NOT NULL,
    lives_after             INT             NOT NULL,
    movement_type           ENUM('CHALLENGE_RECOVERY_CREDIT','LIFE_PURCHASE_CREDIT','CHALLENGE_DEDUCT','LIFE_REVERSAL','INITIAL_CREDIT') NOT NULL,
    source_reference_id     CHAR(36)        NOT NULL,
    reversion_of_id         CHAR(36)        NULL,
    performed_by_actor_id   CHAR(36)        NULL,
    performed_by_actor_role ENUM('ADMIN','GESTOR','PROFESSOR','STUDENT') NULL,
    description              VARCHAR(100)   NULL,
    created_datetime        DATETIME(6)     NOT NULL,
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL,
    last_updated_user       CHAR(36)        NOT NULL,
    is_active                TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_lives_ledgers_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE inventory_items_audit (
    version                 BIGINT AUTO_INCREMENT,
    id                      CHAR(36)        NOT NULL,
    account_id              CHAR(36)        NOT NULL,
    catalog_item_id         CHAR(36)        NOT NULL,
    item_name               VARCHAR(50)     NOT NULL,
    item_type                VARCHAR(50)    NOT NULL,
    item_effect              VARCHAR(50)    NOT NULL,
    applicable_challenge_scope ENUM('NO_EXAMS','ALL','PRACTICAL_ONLY','THEORETICAL_ONLY') NULL,
    order_id                CHAR(36)        NOT NULL,
    status                   ENUM('AVAILABLE','EQUIPPED','RESERVED','CONSUMED') NOT NULL,
    max_charges              INT            NOT NULL,
    remaining_uses          INT             NOT NULL,
    reserved_challenge_id   CHAR(36)        NULL,
    consumed_challenge_id   CHAR(36)        NULL,
    consumed_datetime       DATETIME(6)     NULL,
    created_datetime        DATETIME(6)     NOT NULL,
    created_user            CHAR(36)        NOT NULL,
    last_updated_datetime   DATETIME(6)     NOT NULL,
    last_updated_user       CHAR(36)        NOT NULL,
    is_active                TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_inventory_items_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE coin_holds_audit (
    version             BIGINT AUTO_INCREMENT,
    id                  CHAR(36)        NOT NULL,
    account_id          CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,
    course_id           CHAR(36)        NOT NULL,
    order_id            CHAR(36)        NOT NULL,
    order_type          ENUM('DIRECT_PURCHASE','AUCTION_BID') NOT NULL,
    amount              DECIMAL(12,2)   NOT NULL,
    status              ENUM('PENDING','COMMITTED','RELEASED') NOT NULL,
    expires_at          DATETIME(6)     NOT NULL,
    release_reason      ENUM('AUCTION_LOST','AUCTION_CANCELLED','PURCHASE_NOT_COMPLETED','TTL_EXPIRED','ACCOUNT_DEACTIVATED') NULL,
    created_datetime    DATETIME(6)     NOT NULL,
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL,
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_coin_holds_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE life_holds_audit (
    version             BIGINT AUTO_INCREMENT,
    id                  CHAR(36)        NOT NULL,
    account_id          CHAR(36)        NOT NULL,
    student_id          CHAR(36)        NOT NULL,
    course_id           CHAR(36)        NOT NULL,
    challenge_id        CHAR(36)        NOT NULL,
    quantity            INT             NOT NULL,
    status              ENUM('PENDING','COMMITTED','RELEASED') NOT NULL,
    expires_at          DATETIME(6)     NOT NULL,
    release_reason      ENUM('CHALLENGE_APPROVED','SHIELD_APPLIED','TTL_EXPIRED','ACCOUNT_DEACTIVATED','CHALLENGE_CANCELLED') NULL,
    created_datetime    DATETIME(6)     NOT NULL,
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL,
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_life_holds_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE outbox_events_audit (
    version             BIGINT AUTO_INCREMENT,
    id                  BIGINT          NOT NULL,
    event_id            CHAR(36)        NOT NULL,
    aggregate_type      VARCHAR(60)     NOT NULL,
    aggregate_id        CHAR(36)        NOT NULL,
    partition_key       VARCHAR(100)    NOT NULL,
    event_type          VARCHAR(100)    NOT NULL,
    payload              JSON           NOT NULL,
    published_at         DATETIME(6)    NULL,
    created_datetime    DATETIME(6)     NOT NULL,
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL,
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL,
    PRIMARY KEY (version),
    KEY idx_outbox_events_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE processed_events_audit (
    version               BIGINT AUTO_INCREMENT,
    event_id              CHAR(36)      NOT NULL,
    event_type            VARCHAR(60)   NOT NULL,
    source_service          VARCHAR(60) NOT NULL,
    processed_at            DATETIME(6) NOT NULL,
    result_payload           JSON       NULL,
    created_datetime      DATETIME(6)   NOT NULL,
    created_user          CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL,
    last_updated_user     CHAR(36)        NOT NULL,
    is_active              TINYINT(1)   NOT NULL,
    PRIMARY KEY (version),
    KEY idx_processed_events_audit_event_id (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
