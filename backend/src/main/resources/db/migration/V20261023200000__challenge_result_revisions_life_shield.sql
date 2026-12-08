-- =============================================================================
-- CHALLENGE_RESULT_REVISIONS: estado de vida y escudo despues de cada revision
-- (CHALLENGE_RESULT_RECTIFIED, etapa 2: vidas, escudo y cargas).
-- V20261022160000 ya esta mergeada en develop (PR #378): no se edita, se completa.
--
-- Cada fila guarda, ademas del veredicto, el estado del intento despues de la revision,
-- para que la siguiente sepa que deshacer sin volver a deducirlo:
--   life_lost      el intento le costo una vida al alumno (perdida que sigue vigente).
--   shield_spent   un escudo gasto una carga por este intento (la del cierre o la de una
--                  rectificacion) y sigue gastada.
--   life_recovered un intento LIVES aprobado cuenta como "recupero una vida", haya dejado
--                  asiento o no (en el maximo no lo deja). Solo vale en un LIVES.
-- Sin revision previa el estado inicial se deduce del cierre y del ledger; esta tabla solo
-- guarda lo que dejo cada rectificacion.
--
-- DEFAULT 0 tambien en la tabla espejo. Las filas que ya existen (etapa 1, solo monedas)
-- quedan con los tres en falso, sin backfill: la etapa 1 no guardaba el estado de vida y
-- escudo del cierre, asi que ese 0 no es un dato sino la ausencia de uno. Solo hay
-- desarrollo y esas filas no existen en ningun entorno con datos; si hubiera, habria que
-- derivar el estado del cierre antes de prender la rectificacion.
-- El trigger de INSERT se recrea para copiar las columnas nuevas; sin eso el espejo las
-- perderia. La tabla sigue siendo append-only: no se agrega trigger de UPDATE.
-- =============================================================================
ALTER TABLE challenge_result_revisions
    ADD COLUMN life_lost      TINYINT(1) NOT NULL DEFAULT 0 AFTER verdict,
    ADD COLUMN shield_spent   TINYINT(1) NOT NULL DEFAULT 0 AFTER life_lost,
    ADD COLUMN life_recovered TINYINT(1) NOT NULL DEFAULT 0 AFTER shield_spent;

ALTER TABLE challenge_result_revisions_audit
    ADD COLUMN life_lost      TINYINT(1) NOT NULL DEFAULT 0 AFTER verdict,
    ADD COLUMN shield_spent   TINYINT(1) NOT NULL DEFAULT 0 AFTER life_lost,
    ADD COLUMN life_recovered TINYINT(1) NOT NULL DEFAULT 0 AFTER shield_spent;

DROP TRIGGER trg_challenge_result_revisions_ai;

DELIMITER $$

CREATE TRIGGER trg_challenge_result_revisions_ai AFTER INSERT ON challenge_result_revisions
FOR EACH ROW
BEGIN
    INSERT INTO challenge_result_revisions_audit
        (id, account_id, challenge_id, result_revision, target_coins, applied_coins, verdict,
         life_lost, shield_spent, life_recovered, event_id, created_datetime, created_user,
         last_updated_datetime, last_updated_user, is_active)
    VALUES
        (NEW.id, NEW.account_id, NEW.challenge_id, NEW.result_revision, NEW.target_coins,
         NEW.applied_coins, NEW.verdict, NEW.life_lost, NEW.shield_spent, NEW.life_recovered,
         NEW.event_id, NEW.created_datetime, NEW.created_user, NEW.last_updated_datetime,
         NEW.last_updated_user, NEW.is_active);
END$$

DELIMITER ;
