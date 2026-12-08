-- =============================================================================
-- inventory_items.icon_shape / icon_variant: el icono que el profesor eligio en
-- Mercado para el item (tpi-accounting#390, DEC-046 de Mercado). Llegan en
-- ITEM_CONFIRMED y se guardan por unidad, sin cambiar despues.
-- Opcionales: NULL en los items acreditados antes de este cambio y cuando Mercado no
-- los manda (su propiedad market.events.item-confirmed.icon.enabled apagada). El valor
-- se valida en la aplicacion (ItemIcon) y uno que no sirve se guarda como NULL: es
-- cosmetico y nunca frena una compra pagada. Sin CHECK propio: el tope de forma
-- depende del item_type y los colores son los del UI kit, que pueden crecer.
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita V4, V9 ni
-- V10, que ya estan mergeadas: las completa.
--
-- Van tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V10). La lista incluye equipped_row, que agrego
-- V20261031134916: si faltara, el espejo dejaria de guardar la fila sin ningun error.
-- Esta migracion va despues de esa (antes era V20261025193414). En MySQL el DDL no es transaccional: si la migracion
-- falla entre un DROP y su CREATE, hay que repararla a mano (flyway repair y volver a
-- correr). Es el mismo patron que V20261017002106__add_version_to_coin_holds.sql.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN icon_shape   INT         NULL AFTER applicable_challenge_scope,
    ADD COLUMN icon_variant VARCHAR(16) NULL AFTER icon_shape;

ALTER TABLE inventory_items_audit
    ADD COLUMN icon_shape   INT         NULL AFTER applicable_challenge_scope,
    ADD COLUMN icon_variant VARCHAR(16) NULL AFTER icon_shape;

DROP TRIGGER trg_inventory_items_ai;

DROP TRIGGER trg_inventory_items_au;

DELIMITER $$

CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.icon_shape, NEW.icon_variant, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         icon_shape, icon_variant, order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.icon_shape, NEW.icon_variant, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
