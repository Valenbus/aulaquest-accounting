-- =============================================================================
-- PROCESSED_EVENTS (idempotencia de consumo -- registerIfAbsent)
-- =============================================================================
CREATE TABLE processed_events (
    event_id             CHAR(36)       NOT NULL,
    event_type           VARCHAR(60)    NOT NULL,
    source_service        VARCHAR(60)   NOT NULL,
    processed_at          DATETIME(6)   NOT NULL,
    result_payload         JSON         NULL,
    created_datetime    DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL DEFAULT 1,
    PRIMARY KEY (event_id),
    KEY idx_processed_events_type (event_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
