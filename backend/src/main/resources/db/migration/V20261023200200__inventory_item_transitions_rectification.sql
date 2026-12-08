-- =============================================================================
-- INVENTORY_ITEM_TRANSITIONS: gasto y devolucion de la carga del escudo por una
-- rectificacion de nota (CHALLENGE_RESULT_RECTIFIED, etapa 2).
-- V20261020145753 y V20261021100000 ya estan mergeadas: no se editan, se completan.
--
-- Dos tipos de transicion nuevos, distintos de RESOLVED y de CHARGE_RESTORED:
--   RECTIFICATION_SPENT     aprobado -> desaprobado: el escudo gasta una carga que el cierre
--                           no habia gastado. El escudo no esta reservado (AVAILABLE o
--                           EQUIPPED): from_status es ese estado y to_status el mismo, o
--                           CONSUMED si era la ultima carga. charge_spent = 1.
--   RECTIFICATION_RESTORED  desaprobado -> aprobado: la carga vuelve. Igual que
--                           CHARGE_RESTORED: el mismo estado, o CONSUMED -> AVAILABLE.
--                           charge_spent = 0.
-- No se reutiliza CHARGE_RESTORED a proposito: ese tipo significa "el intento fue
-- revertido" (CHALLENGE_REVERSED), y anyChargeRestored lo usa para rechazar una segunda
-- reversion y una rectificacion. Una devolucion por rectificacion no es una reversion.
--
-- Una rectificacion puede repetirse (aprobado -> desaprobado -> aprobado -> ...), asi que
-- un item gasta y devuelve la carga mas de una vez por intento. Para eso la clave unica
-- suma la revision: result_revision, nullable (las filas viejas no tienen), y el UNIQUE pasa
-- a ser funcional con COALESCE(result_revision, 0), de modo que las filas sin revision
-- conservan exactamente su unicidad anterior. Los dos tipos nuevos exigen la revision y los
-- demas la tienen nula.
-- El UNIQUE viejo era el indice que usaba la FK de item_id: se agrega antes un KEY propio,
-- porque un indice con una parte funcional no sirve de soporte a una FK.
--
-- Conciliacion de cargas:
--   max_charges - remaining_uses = SUM(charge_spent) - (filas CHARGE_RESTORED)
--                                                     - (filas RECTIFICATION_RESTORED)
-- con charge_spent = 1 en RESOLVED y en RECTIFICATION_SPENT.
-- La tabla espejo lleva el mismo ENUM y la columna nueva; el trigger de INSERT se recrea
-- para copiarla. Los CHECK se sueltan antes de tocar la columna que nombran y se recrean.
-- Sin backfill: no hay datos que migrar.
-- =============================================================================
ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_statuses;

ALTER TABLE inventory_item_transitions
    DROP CHECK chk_inventory_item_transitions_charge;

ALTER TABLE inventory_item_transitions
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED') NOT NULL,
    ADD COLUMN result_revision INT NULL AFTER remaining_uses_after;

ALTER TABLE inventory_item_transitions
    ADD KEY idx_inventory_item_transitions_item (item_id),
    DROP INDEX uq_inventory_item_transitions_item_challenge_type,
    ADD UNIQUE KEY uq_inventory_item_transitions_item_challenge_type
        (item_id, challenge_id, transition_type, (COALESCE(result_revision, 0)));

ALTER TABLE inventory_item_transitions
    ADD CONSTRAINT chk_inventory_item_transitions_statuses CHECK (
        (transition_type = 'RESERVED' AND from_status = 'EQUIPPED' AND to_status = 'RESERVED')
        OR (transition_type = 'RELEASED' AND from_status = 'RESERVED' AND to_status = 'AVAILABLE')
        OR (transition_type = 'RESOLVED' AND from_status = 'RESERVED'
            AND to_status IN ('AVAILABLE','CONSUMED'))
        OR (transition_type IN ('CHARGE_RESTORED', 'RECTIFICATION_RESTORED')
            AND (from_status = to_status OR (from_status = 'CONSUMED' AND to_status = 'AVAILABLE')))
        OR (transition_type = 'RECTIFICATION_SPENT' AND from_status IN ('AVAILABLE','EQUIPPED')
            AND to_status IN (from_status, 'CONSUMED'))
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_charge CHECK (
        (charge_spent = 0 OR transition_type IN ('RESOLVED', 'RECTIFICATION_SPENT'))
        AND (transition_type <> 'RECTIFICATION_SPENT' OR charge_spent = 1)
        AND (to_status <> 'CONSUMED' OR (charge_spent = 1 AND remaining_uses_after = 0))
        AND (charge_spent = 0 OR to_status = 'CONSUMED' OR remaining_uses_after > 0)
    ),
    ADD CONSTRAINT chk_inventory_item_transitions_revision CHECK (
        (transition_type IN ('RECTIFICATION_SPENT', 'RECTIFICATION_RESTORED')) = (result_revision IS NOT NULL)
        AND (result_revision IS NULL OR result_revision >= 1)
    );

ALTER TABLE inventory_item_transitions_audit
    MODIFY COLUMN transition_type
        ENUM('RESERVED','RELEASED','RESOLVED','CHARGE_RESTORED','RECTIFICATION_SPENT','RECTIFICATION_RESTORED') NOT NULL,
    ADD COLUMN result_revision INT NULL AFTER remaining_uses_after;

DROP TRIGGER trg_inventory_item_transitions_ai;

DELIMITER $$

CREATE TRIGGER trg_inventory_item_transitions_ai AFTER INSERT ON inventory_item_transitions
FOR EACH ROW
BEGIN
    INSERT INTO inventory_item_transitions_audit
        (id, account_id, item_id, challenge_id, transition_type, from_status, to_status, charge_spent,
         remaining_uses_after, result_revision, created_datetime, created_user, last_updated_datetime,
         last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.item_id, NEW.challenge_id, NEW.transition_type, NEW.from_status,
         NEW.to_status, NEW.charge_spent, NEW.remaining_uses_after, NEW.result_revision,
         NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime, NEW.last_updated_user,
         NEW.is_active);
END$$

DELIMITER ;
