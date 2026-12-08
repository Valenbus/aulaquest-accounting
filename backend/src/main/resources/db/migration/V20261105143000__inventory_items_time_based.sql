-- =============================================================================
-- Boost por tiempo (TTL, tpi-accounting#447, PR A): un ITEM_CONFIRMED con max_charges
-- nulo y duration_minutes se acredita como un item con vencimiento, en vez de
-- responderse ITEM_CREDIT_FAILED con UNSUPPORTED_ITEM_MODE.
--
-- Un TTL no tiene cargas: max_charges y remaining_uses quedan NULOS (no se inventa un 1
-- ni un 0), y lleva duration_minutes y expires_datetime (created_datetime + la duracion; la
-- entidad la calcula con la misma marca que created_datetime). El CHECK nuevo obliga a
-- una de las dos formas.
--
-- Los CHECK que ya existen (max_charges > 0, rango de remaining_uses y CONSUMED) no se
-- tocan: con NULL dan UNKNOWN y MySQL deja pasar la fila. Que un TTL llegue a CONSUMED
-- por vencimiento es de la PR C, que revisa el CHECK de CONSUMED. En inventory_item_transitions,
-- remaining_uses_after pasa a NULL (un TTL no tiene cargas que contar) y su CHECK >= 0
-- tampoco se toca, por lo mismo; el de CONSUMED queda como esta (PR C).
--
-- Va tambien en la tabla espejo y los dos triggers de inventory_items se recrean porque
-- listan las columnas una por una (V10). La lista es la de V20261104144732 mas
-- duration_minutes y expires_datetime: si faltara una, el espejo dejaria de guardarla sin
-- ningun error. El trigger de inventory_item_transitions no cambia: copia
-- NEW.remaining_uses_after, que ahora puede ser NULL. En MySQL el DDL no es
-- transaccional: si la migracion falla entre un DROP y su CREATE, hay que repararla a
-- mano (flyway repair y volver a correr). Mismo patron que V20261104144732.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita ninguna
-- migracion ya mergeada: las completa.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN duration_minutes INT NULL AFTER remaining_uses,
    ADD COLUMN expires_datetime DATETIME(6) NULL AFTER duration_minutes,
    MODIFY COLUMN max_charges INT NULL,
    MODIFY COLUMN remaining_uses INT NULL;

ALTER TABLE inventory_items_audit
    ADD COLUMN duration_minutes INT NULL AFTER remaining_uses,
    ADD COLUMN expires_datetime DATETIME(6) NULL AFTER duration_minutes,
    MODIFY COLUMN max_charges INT NULL,
    MODIFY COLUMN remaining_uses INT NULL;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_charges_or_duration CHECK (
        (max_charges IS NOT NULL AND remaining_uses IS NOT NULL
            AND duration_minutes IS NULL AND expires_datetime IS NULL)
        OR (max_charges IS NULL AND remaining_uses IS NULL
            AND duration_minutes IS NOT NULL AND duration_minutes > 0 AND expires_datetime IS NOT NULL)
    );

ALTER TABLE inventory_item_transitions
    MODIFY COLUMN remaining_uses_after INT NULL;

ALTER TABLE inventory_item_transitions_audit
    MODIFY COLUMN remaining_uses_after INT NULL;

DROP TRIGGER IF EXISTS trg_inventory_items_ai;
DROP TRIGGER IF EXISTS trg_inventory_items_au;
DELIMITER $$
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges, remaining_uses,
         duration_minutes, expires_datetime, equipped_row, reserved_challenge_id, reservation_generation,
         consumed_challenge_id, consumed_datetime, created_datetime, created_user, last_updated_datetime,
         last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.multiplier,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.duration_minutes, NEW.expires_datetime,
         NEW.equipped_row, NEW.reserved_challenge_id, NEW.reservation_generation, NEW.consumed_challenge_id,
         NEW.consumed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges, remaining_uses,
         duration_minutes, expires_datetime, equipped_row, reserved_challenge_id, reservation_generation,
         consumed_challenge_id, consumed_datetime, created_datetime, created_user, last_updated_datetime,
         last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.multiplier,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.duration_minutes, NEW.expires_datetime,
         NEW.equipped_row, NEW.reserved_challenge_id, NEW.reservation_generation, NEW.consumed_challenge_id,
         NEW.consumed_datetime, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;
