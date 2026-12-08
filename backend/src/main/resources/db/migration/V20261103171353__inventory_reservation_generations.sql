-- Keep the generation on a reserved item and in its immutable transition history.
-- NULL denotes rows created by the legacy protocol; their identity is not inferred.
ALTER TABLE inventory_items ADD COLUMN reservation_generation INT NULL AFTER reserved_challenge_id;
ALTER TABLE inventory_items_audit ADD COLUMN reservation_generation INT NULL AFTER reserved_challenge_id;
ALTER TABLE inventory_items ADD CONSTRAINT chk_inventory_items_reservation_generation CHECK (
    reservation_generation IS NULL OR (status = 'RESERVED' AND reservation_generation >= 1));

ALTER TABLE inventory_item_transitions ADD COLUMN reservation_generation INT NULL AFTER result_revision;
ALTER TABLE inventory_item_transitions_audit ADD COLUMN reservation_generation INT NULL AFTER result_revision;
ALTER TABLE inventory_item_transitions
    DROP INDEX uq_inventory_item_transitions_item_challenge_type,
    ADD UNIQUE KEY uq_inventory_item_transitions_item_challenge_type
        (item_id, (COALESCE(challenge_id, '')), transition_type,
         (COALESCE(result_revision, 0)), (COALESCE(reservation_generation, 0))),
    ADD CONSTRAINT chk_inventory_item_transitions_reservation_generation CHECK (
        reservation_generation IS NULL OR (reservation_generation >= 1
            AND transition_type IN ('RESERVED', 'RELEASED', 'RESOLVED')));

DROP TRIGGER IF EXISTS trg_inventory_items_ai;
DROP TRIGGER IF EXISTS trg_inventory_items_au;
DROP TRIGGER IF EXISTS trg_inventory_item_transitions_ai;
DELIMITER $$
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, reservation_generation, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.order_id,
         NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, reservation_generation, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.order_id,
         NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_item_transitions_ai AFTER INSERT ON inventory_item_transitions
FOR EACH ROW
BEGIN
    INSERT INTO inventory_item_transitions_audit
        (id, account_id, item_id, challenge_id, transition_type, from_status, to_status, charge_spent,
         remaining_uses_after, result_revision, reservation_generation, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.item_id, NEW.challenge_id, NEW.transition_type, NEW.from_status,
         NEW.to_status, NEW.charge_spent, NEW.remaining_uses_after, NEW.result_revision, NEW.reservation_generation,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;
