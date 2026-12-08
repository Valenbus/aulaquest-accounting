-- =============================================================================
-- OUTBOX_EVENTS (buzón de salida transitorio -- se purga por job aparte)
-- La única excepción CHAR(36)->BIGINT en todo el esquema es la PK id, para
-- evitar page splits en el índice agrupado de InnoDB con inserción/borrado
-- constante. created_user/last_updated_user siguen siendo CHAR(36).
-- =============================================================================
CREATE TABLE outbox_events (
    id                  BIGINT AUTO_INCREMENT,   -- orden estricto de publicación (no UUID: evita page splits en InnoDB)
    event_id            CHAR(36)        NOT NULL,
    aggregate_type      VARCHAR(60)     NOT NULL,
    aggregate_id        CHAR(36)        NOT NULL,
    partition_key       VARCHAR(100)    NOT NULL,   -- studentId:courseId, key de Kafka
    event_type          VARCHAR(100)    NOT NULL,
    payload              JSON           NOT NULL,
    published_at         DATETIME(6)    NULL,
    created_datetime    DATETIME(6)     NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user        CHAR(36)        NOT NULL,
    last_updated_datetime DATETIME(6)   NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user   CHAR(36)        NOT NULL,
    is_active            TINYINT(1)     NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_outbox_events_event_id (event_id),
    KEY idx_outbox_events_published_id (published_at, id),
    KEY idx_outbox_events_aggregate (aggregate_type, aggregate_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
