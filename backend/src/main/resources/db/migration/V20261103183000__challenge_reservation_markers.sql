-- Round markers and early-release tombstones are business state, not consumed messages.
-- Preserve existing marker identifiers and tenant scope; their hashes cannot be reversed.
CREATE TABLE challenge_reservation_markers (
    id                    CHAR(36) NOT NULL,
    organization_id       CHAR(36) NOT NULL,
    marker_id             CHAR(36) NOT NULL,
    marker_type           VARCHAR(5) NOT NULL,
    generation            INT NOT NULL,
    released              TINYINT(1) NOT NULL,
    created_datetime      DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    created_user          CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    last_updated_user     CHAR(36) NOT NULL,
    is_active             TINYINT(1) NOT NULL DEFAULT 1,
    PRIMARY KEY (id),
    UNIQUE KEY uq_challenge_reservation_markers_org_marker (organization_id, marker_id),
    CONSTRAINT chk_challenge_reservation_markers_state CHECK (
        (marker_type = 'ROUND' AND generation > 0)
        OR (marker_type = 'FENCE' AND generation = 0 AND released = TRUE)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE challenge_reservation_markers_audit (
    version               BIGINT AUTO_INCREMENT PRIMARY KEY,
    id                    CHAR(36) NOT NULL,
    organization_id       CHAR(36) NOT NULL,
    marker_id             CHAR(36) NOT NULL,
    marker_type           VARCHAR(5) NOT NULL,
    generation            INT NOT NULL,
    released              TINYINT(1) NOT NULL,
    created_datetime      DATETIME(6) NOT NULL,
    created_user          CHAR(36) NOT NULL,
    last_updated_datetime DATETIME(6) NOT NULL,
    last_updated_user     CHAR(36) NOT NULL,
    is_active             TINYINT(1) NOT NULL,
    KEY idx_challenge_reservation_markers_audit_id (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

DELIMITER $$
CREATE TRIGGER trg_challenge_reservation_markers_ai AFTER INSERT ON challenge_reservation_markers
FOR EACH ROW
BEGIN
    INSERT INTO challenge_reservation_markers_audit
        (id, organization_id, marker_id, marker_type, generation, released, created_datetime,
         created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.marker_id, NEW.marker_type, NEW.generation, NEW.released,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_challenge_reservation_markers_au AFTER UPDATE ON challenge_reservation_markers
FOR EACH ROW
BEGIN
    INSERT INTO challenge_reservation_markers_audit
        (id, organization_id, marker_id, marker_type, generation, released, created_datetime,
         created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.organization_id, NEW.marker_id, NEW.marker_type, NEW.generation, NEW.released,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;

-- Invalid or incomplete markers deliberately violate generation's NOT NULL constraint:
-- discarding one could reopen an already released reservation.
INSERT INTO challenge_reservation_markers
    (id, organization_id, marker_id, marker_type, generation, released, created_datetime,
     created_user, last_updated_datetime, last_updated_user, is_active)
SELECT UUID(), organization_id, event_id,
       CASE WHEN event_type = 'CHALLENGE_RESERVATION_ROUND' THEN 'ROUND' ELSE 'FENCE' END,
       CASE
           WHEN event_type = 'CHALLENGE_RESERVATION_ROUND'
                AND JSON_TYPE(result_payload) = 'STRING'
                AND REGEXP_LIKE(JSON_UNQUOTE(result_payload), '^[1-9][0-9]{0,9}:(OPEN|RELEASED)$', 'c')
                AND CAST(SUBSTRING_INDEX(JSON_UNQUOTE(result_payload), ':', 1) AS UNSIGNED) <= 2147483647
               THEN CAST(SUBSTRING_INDEX(JSON_UNQUOTE(result_payload), ':', 1) AS UNSIGNED)
           WHEN event_type = 'CHALLENGE_RESERVATION_FENCE'
                AND JSON_TYPE(result_payload) = 'STRING' AND BINARY JSON_UNQUOTE(result_payload) = 'released'
               THEN 0
           ELSE NULL
       END,
       CASE WHEN event_type = 'CHALLENGE_RESERVATION_FENCE'
                 OR SUBSTRING_INDEX(JSON_UNQUOTE(result_payload), ':', -1) = 'RELEASED'
            THEN TRUE ELSE FALSE END,
       created_datetime, created_user, last_updated_datetime, last_updated_user, is_active
FROM processed_events
WHERE event_type IN ('CHALLENGE_RESERVATION_ROUND', 'CHALLENGE_RESERVATION_FENCE');
