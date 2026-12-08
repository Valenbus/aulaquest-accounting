-- Retencion de auditoria (B2, review de la #370): el borrado filtra las tablas espejo por
-- account_id (o cohort_archive_jobs_audit por course_cohort_id) y ninguna lo indexaba, asi que cada
-- tanda recorria la tabla entera. Solo agrega indices: no cambia datos ni columnas. audit_entries ya
-- tiene idx_audit_entries_account_created y student_accounts_audit se borra por id (idx_..._id).

CREATE INDEX idx_audit_entries_audit_account_id ON audit_entries_audit (account_id);
CREATE INDEX idx_challenge_settlements_audit_account_id ON challenge_settlements_audit (account_id);
CREATE INDEX idx_coin_holds_audit_account_id ON coin_holds_audit (account_id);
CREATE INDEX idx_coins_ledgers_audit_account_id ON coins_ledgers_audit (account_id);
CREATE INDEX idx_inventory_item_transitions_audit_account_id ON inventory_item_transitions_audit (account_id);
CREATE INDEX idx_inventory_items_audit_account_id ON inventory_items_audit (account_id);
CREATE INDEX idx_life_holds_audit_account_id ON life_holds_audit (account_id);
CREATE INDEX idx_lives_ledgers_audit_account_id ON lives_ledgers_audit (account_id);
CREATE INDEX idx_revoked_orders_audit_account_id ON revoked_orders_audit (account_id);
CREATE INDEX idx_cohort_archive_jobs_audit_course_cohort_id ON cohort_archive_jobs_audit (course_cohort_id);
