-- =============================================================================
-- COINS_LEDGERS y LIVES_LEDGERS: revision de la rectificacion de cada ajuste
-- (tpi-accounting#456).
--
-- Los movimientos de una cohorte se paginan por transaccion: los asientos de una cuenta
-- que comparten fase y referencia. Un intento puede rectificarse mas de una vez, siempre
-- con la misma referencia (el id_attempt de Motor), asi que sin la revision todas sus
-- rectificaciones quedarian en una sola transaccion. inventory_item_transitions ya la
-- tiene (V20261023200200); aca se suma a los dos ledgers con el mismo nombre y tipo.
--
-- Solo la llevan los ajustes de la rectificacion:
--   coins_ledgers: CHALLENGE_ADJUSTMENT_CREDIT y CHALLENGE_ADJUSTMENT_DEBIT
--   lives_ledgers: CHALLENGE_LOSS_ADJUSTMENT_DEBIT/_CREDIT y
--                  CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT/_CREDIT
-- El CHECK no la exige en esos tipos: los ajustes escritos antes de esta migracion no la
-- tienen y no se pueden completar (los ledgers son inmutables, nunca UPDATE). El codigo la
-- escribe siempre en un ajuste nuevo. Tampoco guarda de que acreditacion viene el ajuste:
-- no se pidio esa trazabilidad.
--
-- Columna nullable al final de la tabla: MySQL la agrega sin reescribir las filas. Va
-- tambien en las tablas espejo, y los triggers de INSERT se recrean para copiarla: si no,
-- el espejo dejaria de guardarla sin ningun error. Las listas de columnas son las de V10
-- mas result_revision. En MySQL el DDL no es transaccional: si la migracion falla entre un
-- DROP y su CREATE, hay que repararla a mano (flyway repair y volver a correr).
-- Version = timestamp real de creacion (skill migraciones-flyway). No edita ninguna
-- migracion ya mergeada: las completa.
-- =============================================================================
ALTER TABLE coins_ledgers
    ADD COLUMN result_revision INT NULL;

ALTER TABLE coins_ledgers
    ADD CONSTRAINT chk_coins_ledgers_result_revision CHECK (
        result_revision IS NULL
        OR (result_revision >= 1
            AND movement_type IN ('CHALLENGE_ADJUSTMENT_CREDIT', 'CHALLENGE_ADJUSTMENT_DEBIT'))
    );

ALTER TABLE coins_ledgers_audit
    ADD COLUMN result_revision INT NULL;

ALTER TABLE lives_ledgers
    ADD COLUMN result_revision INT NULL;

ALTER TABLE lives_ledgers
    ADD CONSTRAINT chk_lives_ledgers_result_revision CHECK (
        result_revision IS NULL
        OR (result_revision >= 1
            AND movement_type IN ('CHALLENGE_LOSS_ADJUSTMENT_DEBIT', 'CHALLENGE_LOSS_ADJUSTMENT_CREDIT',
                                  'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT', 'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT'))
    );

ALTER TABLE lives_ledgers_audit
    ADD COLUMN result_revision INT NULL;

DROP TRIGGER trg_coins_ledgers_ai;
DROP TRIGGER trg_lives_ledgers_ai;

DELIMITER $$

CREATE TRIGGER trg_coins_ledgers_ai AFTER INSERT ON coins_ledgers
FOR EACH ROW
BEGIN
    INSERT INTO coins_ledgers_audit
        (id, account_id, amount, balance_after, movement_type, source_reference_id, reversion_of_id,
         performed_by_actor_id, performed_by_actor_role, description, result_revision,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.amount, NEW.balance_after, NEW.movement_type, NEW.source_reference_id,
         NEW.reversion_of_id, NEW.performed_by_actor_id, NEW.performed_by_actor_role, NEW.description,
         NEW.result_revision, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

CREATE TRIGGER trg_lives_ledgers_ai AFTER INSERT ON lives_ledgers
FOR EACH ROW
BEGIN
    INSERT INTO lives_ledgers_audit
        (id, account_id, quantity, lives_after, movement_type, source_reference_id, reversion_of_id,
         performed_by_actor_id, performed_by_actor_role, description, result_revision,
         created_datetime, created_user, last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.quantity, NEW.lives_after, NEW.movement_type, NEW.source_reference_id,
         NEW.reversion_of_id, NEW.performed_by_actor_id, NEW.performed_by_actor_role, NEW.description,
         NEW.result_revision, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
