-- =============================================================================
-- inventory_items.equipped_row: fila de la mochila donde el alumno equipo el item.
-- La fila decide en que desafios entra: PRACTICAL solo en practicos, THEORETICAL solo
-- en teoricos y EXERCISES_ONLY en cualquier desafio que no sea examen. Se guarda mientras
-- el item esta EQUIPPED o RESERVED y vuelve a NULL en cualquier otro estado.
--
-- Filas viejas: un item EQUIPPED cuyo alcance admite una sola fila la recibe
-- (PRACTICAL_ONLY, THEORETICAL_ONLY, NO_EXAMS). Uno de alcance ALL o sin alcance no
-- tiene como saber la fila, asi que se desequipa: el alumno lo vuelve a equipar
-- eligiendo la fila. Un item RESERVED queda con la fila en NULL hasta que su desafio
-- lo libere o lo consuma; no hay nada en produccion.
--
-- Va tambien en la tabla espejo, y los dos triggers se recrean porque listan las
-- columnas una por una (V10). En MySQL el DDL no es transaccional: si la migracion
-- falla entre el DROP y el CREATE de un trigger, hay que repararla a mano (flyway
-- repair y volver a correr). Es el mismo patron que V20261004172124.
-- =============================================================================
ALTER TABLE inventory_items
    ADD COLUMN equipped_row ENUM('PRACTICAL','THEORETICAL','EXERCISES_ONLY') NULL AFTER remaining_uses;

ALTER TABLE inventory_items_audit
    ADD COLUMN equipped_row ENUM('PRACTICAL','THEORETICAL','EXERCISES_ONLY') NULL AFTER remaining_uses;

DROP TRIGGER trg_inventory_items_ai;
DROP TRIGGER trg_inventory_items_au;

DELIMITER $$

CREATE TRIGGER trg_inventory_items_ai AFTER INSERT ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_inventory_items_au AFTER UPDATE ON inventory_items
FOR EACH ROW
BEGIN
    INSERT INTO inventory_items_audit
        (id, account_id, catalog_item_id, item_name, item_type, item_effect, applicable_challenge_scope,
         order_id, status, max_charges, remaining_uses, equipped_row,
         reserved_challenge_id, consumed_challenge_id, consumed_datetime,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.catalog_item_id, NEW.item_name, NEW.item_type, NEW.item_effect, NEW.applicable_challenge_scope,
         NEW.order_id, NEW.status, NEW.max_charges, NEW.remaining_uses, NEW.equipped_row,
         NEW.reserved_challenge_id, NEW.consumed_challenge_id, NEW.consumed_datetime,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;

UPDATE inventory_items
   SET equipped_row = CASE applicable_challenge_scope
                          WHEN 'PRACTICAL_ONLY' THEN 'PRACTICAL'
                          WHEN 'THEORETICAL_ONLY' THEN 'THEORETICAL'
                          WHEN 'NO_EXAMS' THEN 'EXERCISES_ONLY'
                      END,
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE status = 'EQUIPPED'
   AND applicable_challenge_scope IN ('PRACTICAL_ONLY', 'THEORETICAL_ONLY', 'NO_EXAMS');

UPDATE inventory_items
   SET status = 'AVAILABLE',
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE status = 'EQUIPPED'
   AND equipped_row IS NULL;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_equipped_row CHECK (
        (status = 'EQUIPPED' AND equipped_row IS NOT NULL)
        OR status = 'RESERVED'
        OR (status NOT IN ('EQUIPPED', 'RESERVED') AND equipped_row IS NULL)
    );
