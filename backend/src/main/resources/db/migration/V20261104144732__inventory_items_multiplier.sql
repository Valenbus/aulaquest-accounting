-- =============================================================================
-- inventory_items.multiplier: factor de un boost (tpi-accounting#439). Llega en
-- ITEM_CONFIRMED y se guarda por unidad, sin cambiar despues, para devolverlo en
-- reserved_items: Motor aplica el factor que el alumno compro. NULL en lo que no es
-- boost y en los boosts acreditados antes de este cambio: no hay backfill, y esos
-- boosts quedan EQUIPPED sin entrar a ningun desafio (ChallengeItemSelector).
-- DECIMAL(6,2) alcanza el maximo acordado con Motor, 9999.99.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V4, V9,
-- V10 ni V20261103171353, que ya estan mergeadas: las completa.
--
-- Va tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V10). La lista es la de V20261103171353 mas multiplier: si
-- faltara una, el espejo dejaria de guardarla sin ningun error. En MySQL el DDL no es
-- transaccional: si la migracion falla entre un DROP y su CREATE, hay que repararla a
-- mano (flyway repair y volver a correr). Mismo patron que V20261101235411.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN multiplier DECIMAL(6,2) NULL AFTER consumption_rule;

ALTER TABLE inventory_items_audit
    ADD COLUMN multiplier DECIMAL(6,2) NULL AFTER consumption_rule;

DROP TRIGGER IF EXISTS trg_inventory_items_ai;
DROP TRIGGER IF EXISTS trg_inventory_items_au;
DELIMITER $$
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges, remaining_uses,
         equipped_row, reserved_challenge_id, reservation_generation, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.multiplier,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges, remaining_uses,
         equipped_row, reserved_challenge_id, reservation_generation, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.multiplier,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;
