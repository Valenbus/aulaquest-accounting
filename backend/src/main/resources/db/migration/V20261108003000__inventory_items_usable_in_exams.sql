-- =============================================================================
-- usable_in_exams (tpi-market#352): si un item tambien entra en examenes deja de
-- ser un alcance y pasa a ser un dato propio del item. Mercado lo manda en
-- ITEM_CONFIRMED como booleano obligatorio; true es "tambien en examenes", nunca
-- "solo en examenes". El alcance NO_EXAMS y la fila EXERCISES_ONLY de la mochila,
-- que existian solo para eso, se eliminan sin periodo de transicion (decision del
-- 2026-11-06 con Mercado en el issue: los items anteriores quedan deprecados).
--
-- Filas viejas (no hay nada en produccion): los items ALL, PRACTICAL_ONLY,
-- THEORETICAL_ONLY o sin alcance entraban en examenes, asi que quedan en true. Uno
-- NO_EXAMS pasa a ALL con false, que es lo mismo. Un item EQUIPPED en la fila
-- EXERCISES_ONLY se desequipa (no hay como saber la fila nueva: el alumno lo vuelve
-- a equipar eligiendola); uno RESERVED queda con la fila en NULL hasta que su
-- desafio lo libere o lo consuma, igual que en V20261031134916.
--
-- Los ENUM no se achican: la tabla espejo guarda filas historicas con NO_EXAMS y
-- EXERCISES_ONLY (es append-only, no se reescribe) y SchemaConformanceTest exige el
-- mismo tipo en la base y en el espejo. En la tabla base los valores viejos quedan
-- prohibidos con un CHECK.
--
-- usable_in_exams es NOT NULL con DEFAULT 1, que completa las filas existentes con lo
-- que ya valia para ellas. La aplicacion siempre lo escribe (la entidad lo toma del
-- ITEM_CONFIRMED, donde es obligatorio); el DEFAULT queda para las filas armadas a
-- mano. En el espejo va NULL, porque las filas historicas anteriores no lo tienen.
--
-- Los dos triggers de inventory_items se recrean porque listan las columnas una por
-- una (V10). La lista es la de V20261105143000 mas usable_in_exams: si faltara una,
-- el espejo dejaria de guardarla sin ningun error. Se recrean antes de los UPDATE
-- para que el espejo registre los cambios con la columna nueva. En MySQL el DDL no
-- es transaccional: si la migracion falla entre un DROP y su CREATE, hay que
-- repararla a mano (flyway repair y volver a correr). Mismo patron que
-- V20261105143000. Version = timestamp real de creacion (skill migraciones-flyway).
-- No edita ninguna migracion ya mergeada.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN usable_in_exams TINYINT(1) NOT NULL DEFAULT 1 AFTER applicable_challenge_scope;

ALTER TABLE inventory_items_audit
    ADD COLUMN usable_in_exams TINYINT(1) NULL AFTER applicable_challenge_scope;

DROP TRIGGER IF EXISTS trg_inventory_items_ai;
DROP TRIGGER IF EXISTS trg_inventory_items_au;
DELIMITER $$
CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         usable_in_exams, icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges,
         remaining_uses, duration_minutes, expires_datetime, equipped_row, reserved_challenge_id,
         reservation_generation, consumed_challenge_id, consumed_datetime, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.usable_in_exams, NEW.icon_shape, NEW.icon_variant,
         NEW.consumption_rule, NEW.multiplier, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.duration_minutes, NEW.expires_datetime, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         usable_in_exams, icon_shape, icon_variant, consumption_rule, multiplier, order_id, status, max_charges,
         remaining_uses, duration_minutes, expires_datetime, equipped_row, reserved_challenge_id,
         reservation_generation, consumed_challenge_id, consumed_datetime, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect,
         NEW.applicable_challenge_scope, NEW.usable_in_exams, NEW.icon_shape, NEW.icon_variant,
         NEW.consumption_rule, NEW.multiplier, NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses,
         NEW.duration_minutes, NEW.expires_datetime, NEW.equipped_row, NEW.reserved_challenge_id,
         NEW.reservation_generation, NEW.consumed_challenge_id, NEW.consumed_datetime, NEW.created_datetime,
         NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$
DELIMITER ;

UPDATE inventory_items
   SET applicable_challenge_scope = 'ALL',
       usable_in_exams = 0,
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE applicable_challenge_scope = 'NO_EXAMS';

UPDATE inventory_items
   SET status = 'AVAILABLE',
       equipped_row = NULL,
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE status = 'EQUIPPED'
   AND equipped_row = 'EXERCISES_ONLY';

UPDATE inventory_items
   SET equipped_row = NULL,
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE status = 'RESERVED'
   AND equipped_row = 'EXERCISES_ONLY';

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_scope_not_legacy CHECK (
        applicable_challenge_scope IS NULL OR applicable_challenge_scope <> 'NO_EXAMS'
    ),
    ADD CONSTRAINT chk_inventory_items_equipped_row_not_legacy CHECK (
        equipped_row IS NULL OR equipped_row <> 'EXERCISES_ONLY'
    );
