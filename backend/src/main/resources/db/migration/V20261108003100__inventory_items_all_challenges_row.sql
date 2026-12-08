-- =============================================================================
-- Fila ALL_CHALLENGES de la mochila (contrato de equipamiento de la PR #470, con el
-- front): un item de alcance ALL se puede equipar en una tercera fila que entra en
-- desafios practicos y teoricos. Que entre en un examen lo sigue decidiendo
-- usable_in_exams (V20261108003000), no la fila.
--
-- equipped_row suma 'ALL_CHALLENGES' al ENUM, en la tabla base y en la espejo
-- (SchemaConformanceTest exige el mismo tipo). Agregar un valor al final de un ENUM no
-- toca las filas existentes. 'EXERCISES_ONLY' queda en el tipo por las filas
-- historicas del espejo y lo sigue prohibiendo chk_inventory_items_equipped_row_not_legacy.
--
-- CHECK nuevo: ALL_CHALLENGES solo con alcance ALL. Un item PRACTICAL_ONLY o
-- THEORETICAL_ONLY nunca va en esa fila.
--
-- applicable_challenge_scope pasa a ser obligatorio (decision 2026-11-07): todo item es
-- ALL, PRACTICAL_ONLY o THEORETICAL_ONLY, y ITEM_CONFIRMED lo trae siempre. Las filas con
-- NULL pasan a ALL, que es como se leian. La columna queda NOT NULL y sin DEFAULT: todo
-- insert tiene que mandarlo. En el espejo sigue NULL, por las filas historicas.
--
-- Ningun item esta hoy en ALL_CHALLENGES, y los que estan en PRACTICAL o THEORETICAL
-- siguen igual. Los triggers no cambian: ya copian NEW.equipped_row y el alcance. Version = timestamp real de creacion (skill migraciones-flyway). No
-- edita ninguna migracion ya mergeada.
-- =============================================================================
ALTER TABLE inventory_items
    MODIFY COLUMN equipped_row ENUM('PRACTICAL','THEORETICAL','EXERCISES_ONLY','ALL_CHALLENGES') NULL;

ALTER TABLE inventory_items_audit
    MODIFY COLUMN equipped_row ENUM('PRACTICAL','THEORETICAL','EXERCISES_ONLY','ALL_CHALLENGES') NULL;

UPDATE inventory_items
   SET applicable_challenge_scope = 'ALL',
       last_updated_user = '00000000-0000-0000-0000-000000000000'
 WHERE applicable_challenge_scope IS NULL;

ALTER TABLE inventory_items
    MODIFY COLUMN applicable_challenge_scope ENUM('NO_EXAMS','ALL','PRACTICAL_ONLY','THEORETICAL_ONLY') NOT NULL;

ALTER TABLE inventory_items
    ADD CONSTRAINT chk_inventory_items_all_challenges_row CHECK (
        equipped_row IS NULL OR equipped_row <> 'ALL_CHALLENGES' OR applicable_challenge_scope = 'ALL'
    );
