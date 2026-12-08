-- Retencion de auditoria (plan 8, B26): el borrado filtra estas tablas espejo por account_id y
-- V20261023193000 no indexo challenge_result_revisions_audit, asi que cada tanda recorria la tabla
-- entera. challenge_reservation_markers_audit ya tiene el suyo (V20261104090000, renombrado en
-- V20261104100000 a idx_challenge_reservation_markers_audit_account). Solo agrega el indice que
-- falta, con el mismo nombre que los de las demas tablas _audit: no cambia datos ni columnas.

CREATE INDEX idx_challenge_result_revisions_audit_account_id ON challenge_result_revisions_audit (account_id);
