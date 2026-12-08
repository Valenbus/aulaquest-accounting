-- =============================================================================
-- Acreditacion y debito manual de monedas por una persona (profesor o admin).
-- Version = timestamp real de creacion (skill migraciones-flyway). Completa las
-- migraciones anteriores del ENUM sin editarlas; los valores nuevos van al final, asi
-- MySQL no reescribe filas. La tabla espejo lleva el mismo ENUM: si no, el trigger de
-- V10 falla y se revierte el asiento.
--
-- Los dos tipos entran juntos aunque el debito arranque apagado
-- (app.coins.grant.debit-enabled): prenderlo es un cambio de configuracion y no pide
-- otra migracion.
--
-- Un movimiento manual es el otro caso, ademas de la reversion, que lleva actor: lo
-- decidio una persona. El CHECK de V2 lo prohibia, asi que se reemplaza; las filas
-- existentes siguen cumpliendolo. Cambia de nombre porque ya no habla solo de reversiones.
--
-- Una operacion escribe un asiento por cuenta: source_reference_id es el grant_id, el
-- mismo en todos los asientos de la operacion. Para otro movement_type las expresiones
-- dan NULL y los NULL no colisionan en un UNIQUE, igual que
-- uq_coins_ledgers_challenge_credit.
-- =============================================================================
ALTER TABLE coins_ledgers
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT') NOT NULL;

ALTER TABLE coins_ledgers_audit
    MODIFY movement_type ENUM('CHALLENGE_CREDIT','DIRECT_PURCHASE_DEBIT','AUCTION_WIN_DEBIT','COINS_REVERSAL','COLLECTIVE_PURCHASE_DEBIT','COLLECTIVE_FORFEIT_DEBIT','CHALLENGE_ADJUSTMENT_CREDIT','CHALLENGE_ADJUSTMENT_DEBIT','CHEST_REWARD_CREDIT','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT') NOT NULL;

ALTER TABLE coins_ledgers
    ADD CONSTRAINT chk_coins_ledgers_performed_by_actor CHECK (
        (movement_type IN ('COINS_REVERSAL','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT')
            AND performed_by_actor_id IS NOT NULL AND performed_by_actor_role IS NOT NULL)
        OR (movement_type NOT IN ('COINS_REVERSAL','MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT')
            AND performed_by_actor_id IS NULL AND performed_by_actor_role IS NULL)
    );

ALTER TABLE coins_ledgers
    ADD UNIQUE KEY uq_coins_ledgers_manual_grant
        ((CASE WHEN movement_type IN ('MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT') THEN account_id END),
         (CASE WHEN movement_type IN ('MANUAL_GRANT_CREDIT','MANUAL_GRANT_DEBIT') THEN source_reference_id END));

-- Al final: los dos CHECK conviven porque ninguna fila es MANUAL_* todavia, y asi la tabla
-- nunca queda sin esta restriccion si una sentencia anterior falla (el DDL de MySQL no se revierte).
ALTER TABLE coins_ledgers
    DROP CHECK chk_coins_ledgers_reversal_actor;
