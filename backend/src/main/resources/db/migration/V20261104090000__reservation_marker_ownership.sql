-- Legacy hashes cannot be reversed; retain them without inventing an owner.
ALTER TABLE challenge_reservation_markers
    ADD COLUMN account_id CHAR(36) NULL,
    ADD COLUMN challenge_id CHAR(36) NULL,
    ADD COLUMN fence_generation INT NULL,
    ADD CONSTRAINT fk_reservation_marker_account FOREIGN KEY (account_id) REFERENCES student_accounts(id),
    ADD CONSTRAINT chk_reservation_marker_owner CHECK (
        (account_id IS NULL AND challenge_id IS NULL AND fence_generation IS NULL)
        OR (account_id IS NOT NULL AND challenge_id IS NOT NULL AND fence_generation IS NOT NULL
            AND ((marker_type = 'ROUND' AND fence_generation = 0)
                 OR (marker_type = 'FENCE' AND fence_generation > 0)))
    ),
    ADD UNIQUE KEY uq_reservation_marker_identity
        (organization_id, account_id, challenge_id, marker_type, fence_generation);

ALTER TABLE challenge_reservation_markers_audit
    ADD COLUMN account_id CHAR(36) NULL,
    ADD COLUMN challenge_id CHAR(36) NULL,
    ADD COLUMN fence_generation INT NULL,
    ADD INDEX idx_reservation_markers_audit_account (account_id);

DROP TRIGGER trg_challenge_reservation_markers_ai;
DROP TRIGGER trg_challenge_reservation_markers_au;
DELIMITER $$
CREATE TRIGGER trg_challenge_reservation_markers_ai AFTER INSERT ON challenge_reservation_markers
FOR EACH ROW
BEGIN
    INSERT INTO challenge_reservation_markers_audit
        (id, organization_id, marker_id, marker_type, generation, released, created_datetime,
         created_user, last_updated_datetime, last_updated_user, is_active, account_id, challenge_id, fence_generation)
    VALUES
        (NEW.id, NEW.organization_id, NEW.marker_id, NEW.marker_type, NEW.generation, NEW.released,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active,
         NEW.account_id, NEW.challenge_id, NEW.fence_generation);
END$$
CREATE TRIGGER trg_challenge_reservation_markers_au AFTER UPDATE ON challenge_reservation_markers
FOR EACH ROW
BEGIN
    INSERT INTO challenge_reservation_markers_audit
        (id, organization_id, marker_id, marker_type, generation, released, created_datetime,
         created_user, last_updated_datetime, last_updated_user, is_active, account_id, challenge_id, fence_generation)
    VALUES
        (NEW.id, NEW.organization_id, NEW.marker_id, NEW.marker_type, NEW.generation, NEW.released,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active,
         NEW.account_id, NEW.challenge_id, NEW.fence_generation);
END$$
DELIMITER ;
