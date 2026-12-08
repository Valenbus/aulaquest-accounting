-- Preserve the constraints introduced in V20261104090000 while aligning their names
-- with the schema convention. The prior migration is already on develop.
ALTER TABLE challenge_reservation_markers
    DROP FOREIGN KEY fk_reservation_marker_account;

ALTER TABLE challenge_reservation_markers
    RENAME INDEX fk_reservation_marker_account TO idx_challenge_reservation_markers_account,
    RENAME INDEX uq_reservation_marker_identity TO uq_challenge_reservation_markers_identity,
    DROP CHECK chk_reservation_marker_owner,
    ADD CONSTRAINT chk_challenge_reservation_markers_owner CHECK (
        (account_id IS NULL AND challenge_id IS NULL AND fence_generation IS NULL)
        OR (account_id IS NOT NULL AND challenge_id IS NOT NULL AND fence_generation IS NOT NULL
            AND ((marker_type = 'ROUND' AND fence_generation = 0)
                 OR (marker_type = 'FENCE' AND fence_generation > 0)))
    ),
    ADD CONSTRAINT fk_challenge_reservation_markers_account FOREIGN KEY (account_id)
        REFERENCES student_accounts(id) ON UPDATE RESTRICT ON DELETE RESTRICT;

ALTER TABLE challenge_reservation_markers_audit
    RENAME INDEX idx_reservation_markers_audit_account
        TO idx_challenge_reservation_markers_audit_account;
