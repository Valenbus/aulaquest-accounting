-- =============================================================================
-- LIVES_LEDGERS: ajustes por rectificacion de nota y reversion sin asiento original
-- (CHALLENGE_RESULT_RECTIFIED, etapa 2). V3, V9 y V20260925122321 estan mergeadas: no
-- se editan, se completan con esta migracion.
--
-- Cuatro tipos de asiento nuevos. Son cuatro y no dos porque la conciliacion de
-- totalLivesLost tiene que saber si un asiento mueve ese contador, y con quantity = 0
-- (el alumno en cero o en el maximo) la cantidad no lo dice:
--   CHALLENGE_LOSS_ADJUSTMENT_DEBIT       aprobado -> desaprobado sin escudo: se pierde
--                                         la vida. quantity -1, o 0 si el alumno estaba
--                                         en cero. totalLivesLost sube 1.
--   CHALLENGE_LOSS_ADJUSTMENT_CREDIT      desaprobado -> aprobado: se devuelve la vida
--                                         perdida, truncada en el maximo de PAR-12.
--                                         quantity 0 o +1. totalLivesLost baja 1.
--   CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT   LIVES aprobado -> desaprobado: se quita la vida
--                                         de la recuperacion. quantity -1. No toca
--                                         totalLivesLost.
--   CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT  LIVES desaprobado -> aprobado: se acredita una
--                                         vida, truncada en el maximo. quantity 0 o +1.
-- Ninguno es una reversion: reversion_of_id y el actor quedan nulos, como en el resto de
-- los asientos que no son LIFE_REVERSAL, asi que chk_lives_ledgers_reversal_actor no cambia.
--
-- Reversion sin asiento original: un LIVES aprobado en el maximo no deja asiento, y su
-- reversion igual quita una vida. Ese LIFE_REVERSAL no tiene a quien apuntar, asi que
-- reversion_of_id puede ser nulo solo en LIFE_REVERSAL (antes, LIFE_REVERSAL exigia el
-- vinculo). Como el UNIQUE de reversion_of_id no frena un NULL, la segunda defensa de
-- "un intento se revierte una sola vez" es un indice unico funcional por cuenta e
-- intento, solo para ese caso: para cualquier otro asiento la expresion da NULL y los NULL
-- no colisionan (mismo recurso que uq_lives_ledgers_initial_credit).
--
-- Los valores nuevos van al final del ENUM, asi MySQL no reescribe las filas existentes.
-- La tabla espejo lleva el mismo ENUM: si no, el trigger de V10 falla al copiar una fila
-- con el valor nuevo y se revierte el asiento. Los triggers no se recrean. Los CHECK se
-- sueltan antes de tocar la columna que nombran y se recrean despues.
-- Sin backfill: no hay datos que migrar.
-- =============================================================================
ALTER TABLE lives_ledgers
    DROP CHECK chk_lives_ledgers_quantity_sign;

ALTER TABLE lives_ledgers
    DROP CHECK chk_lives_ledgers_reversion_link;

ALTER TABLE lives_ledgers
    MODIFY COLUMN movement_type ENUM('CHALLENGE_RECOVERY_CREDIT','LIFE_PURCHASE_CREDIT','CHALLENGE_DEDUCT','LIFE_REVERSAL','INITIAL_CREDIT','CHALLENGE_LOSS_ADJUSTMENT_DEBIT','CHALLENGE_LOSS_ADJUSTMENT_CREDIT','CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT','CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT') NOT NULL;

ALTER TABLE lives_ledgers_audit
    MODIFY COLUMN movement_type ENUM('CHALLENGE_RECOVERY_CREDIT','LIFE_PURCHASE_CREDIT','CHALLENGE_DEDUCT','LIFE_REVERSAL','INITIAL_CREDIT','CHALLENGE_LOSS_ADJUSTMENT_DEBIT','CHALLENGE_LOSS_ADJUSTMENT_CREDIT','CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT','CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT') NOT NULL;

ALTER TABLE lives_ledgers
    ADD CONSTRAINT chk_lives_ledgers_quantity_sign CHECK (
        (movement_type = 'CHALLENGE_RECOVERY_CREDIT' AND quantity = 1)
        OR (movement_type = 'CHALLENGE_DEDUCT' AND quantity = -1)
        OR (movement_type IN ('LIFE_PURCHASE_CREDIT', 'INITIAL_CREDIT') AND quantity >= 0)
        OR (movement_type = 'CHALLENGE_LOSS_ADJUSTMENT_DEBIT' AND quantity IN (-1, 0))
        OR (movement_type IN ('CHALLENGE_LOSS_ADJUSTMENT_CREDIT', 'CHALLENGE_RECOVERY_ADJUSTMENT_CREDIT')
            AND quantity IN (0, 1))
        OR (movement_type = 'CHALLENGE_RECOVERY_ADJUSTMENT_DEBIT' AND quantity = -1)
        OR movement_type = 'LIFE_REVERSAL'
    ),
    ADD CONSTRAINT chk_lives_ledgers_reversion_link CHECK (
        reversion_of_id IS NULL OR movement_type = 'LIFE_REVERSAL'
    ),
    ADD UNIQUE KEY uq_lives_ledgers_attempt_reversal
        ((CASE WHEN movement_type = 'LIFE_REVERSAL' AND reversion_of_id IS NULL
               THEN CONCAT(account_id, ':', source_reference_id) END));
