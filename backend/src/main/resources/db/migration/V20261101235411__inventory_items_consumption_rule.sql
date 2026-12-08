-- =============================================================================
-- inventory_items.consumption_rule: cuando un boost gasta una carga al cerrar un
-- intento (tpi-accounting#148, Fase 3). Llega en ITEM_CONFIRMED (Mercado lo manda,
-- confirmado en tpi-market#254) y se guarda por unidad, sin cambiar despues.
-- ALWAYS_CONSUME gasta en cualquier cierre; CONSUME_ON_PASS_ONLY solo si el intento
-- se aprueba (acordado con Motor en tpi-engine-challenge#362: la regla la aplica
-- Accounting). NULL en los items acreditados antes de este cambio y en los escudos
-- (Mercado lo manda en null): la aplicacion lo lee como ALWAYS_CONSUME, que es como
-- se gastaban hasta ahora. Cualquier otro valor no llega a la tabla: el item no se
-- acredita (ITEM_CREDIT_FAILED con INVALID_ITEM).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V4, V9 ni
-- V10, que ya estan mergeadas: las completa.
--
-- Va tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V10). La lista es la de V20261101161924 (icon_shape,
-- icon_variant y equipped_row incluidos) mas consumption_rule: si faltara una, el
-- espejo dejaria de guardarla sin ningun error. En MySQL el DDL no es transaccional:
-- si la migracion falla entre un DROP y su CREATE, hay que repararla a mano (flyway
-- repair y volver a correr). Es el mismo patron que V20261101161924.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN consumption_rule ENUM('ALWAYS_CONSUME','CONSUME_ON_PASS_ONLY') NULL AFTER icon_variant;

ALTER TABLE inventory_items_audit
    ADD COLUMN consumption_rule ENUM('ALWAYS_CONSUME','CONSUME_ON_PASS_ONLY') NULL AFTER icon_variant;

DROP TRIGGER trg_inventory_items_ai;

DROP TRIGGER trg_inventory_items_au;

DELIMITER $$

CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, consumption_rule, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.icon_shape, NEW.icon_variant, NEW.consumption_rule, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
